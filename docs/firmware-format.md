<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
<!-- Copyright (C) 2026 feiudfyg -->

# Technics / Airoha 固件包格式与“魔改”可行性

本文主要讨论离线分析和只读实验；1.030 降级和 key 恢复的实机过程见
`docs/az100-downgrade-key.md`。固件写入有变砖风险，尤其是修改过容器、校验或分区布局的镜像。

## 1. 结论

- 下载到的 `.bin` 不是裸固件，而是 Airoha FOTA Package Tool 生成的容器。
- 容器由 `0x100` 字节头、TLV 元数据和一段固件 blob 组成。
- 当前所有 Technics 包（AZ70/A800/AZ60/AZ40/AZ80/AZ60M2/AZ40M2/AZ100/A1000）的 `BASIC_INFO` 都是：
  - `compression_type = 2` (`LZMA_AES`)
  - `integrity_check_type = 1` (`SHA256`)
- 固件 blob 从 `0x1000` 开始，是 **AES-CBC 加密后的 LZMA 数据**，不是可直接反汇编的代码。
- 容器头只有 SHA-256，没有 RSA/ECDSA 签名；`INTEGRITY_VERIFY_INFO` 保存的是解压后各 section 的 SHA-256。
- App 侧只验证容器头 SHA-256 和服务器 XML 的 CRC32；App 不解密固件，也不验证固件代码签名。
- 默认 Airoha ATK 的 AES key/IV（`000102...0f` / `bc66c890c4cd287c`）对 Technics 包无效。
- 厂商 AES-128 key/IV 已从 1.030 的 bootloader 中恢复，且同样适用于 1.040：
  - IV: `nt79lw7tpmd70qso`（flash `0x0800BA88`）
  - key: `asny5xtsxbvb6ziq`（flash `0x0800BB62`）
- 1.040 只是关闭了 RACE `0x1680`/放宽了 `1027` 的读取范围；FOTA 包本身仍用同一密钥，bootloader 不随普通 FOTA 更新。恢复过程见 `docs/az100-downgrade-key.md`。
- 因此现在可以做：完整解密、拆分、修改、重新加密/压缩和重新打包；设备端是否接受修改后的镜像仍需实测。

## 2. 容器布局

```
0x0000  32 bytes   SHA-256(file[0x100:])
0x0020  224 bytes  0xFF padding
0x0100  TLV 头
0x1000  固件 blob（长度 = BASIC_INFO.firmware_size）
EOF
```

`SHA-256(file[0x100:])` 与 `0x0000` 处的 32 字节一致；`0x0020..0x00FF` 必须全为 `0xFF`。

### TLV

小端：

| type | 名称 | 内容 |
|---|---|---|
| `0x0011` | BASIC_INFO | `u8 compression`、`u8 integrity`、`u32 firmware_offset`、`u32 firmware_size` |
| `0x0012` | MOVER_INFO | `u32 count`，随后 `count` 个 `{u32 source_offset, u32 decompressed_size, u32 dest_offset}` |
| `0x0013` | VERSION_INFO | 容器格式字符串，例如 `v1.0.0` 或 `verion_string` |
| `0x0014` | INTEGRITY_VERIFY_INFO | `u32 count`，随后 `count` 个 32 字节 SHA-256（解压后 section） |
| `0x0020` | DEVICE_NAME_INFO | 例如 `ab158x`、`AB1565` |
| `0x0021` | DEVICE_TYPE_INFO | 例如 `earbuds_ref_design` |
| `0x00F0` | IS_NVDM_INCOMPATIBLE_FLAG | 1 字节标志 |
| `0xFFFF` | 结束标记 | |

MOVER_INFO 的 `source_offset` 是**完整解压镜像内的偏移**。LZMA 流从 `BASIC_INFO.firmware_offset`（通常 `0x1000`）开始，所以解压流中的下标要减去 `firmware_offset`：`raw_offset = source_offset - firmware_offset`。相邻 section 满足：

```
section[i].source_offset + section[i].decompressed_size == section[i+1].source_offset
```

### AZ100 1.040 实例

```
file size       0x217f20 (2,195,232)
header SHA256   59590aba8975a42fcfe4dfa071ee53c4b1b5091d833184a1059e37c414f2c655
CRC32           2be1eadc
compression     2 (LZMA_AES)
integrity       1 (SHA256)
firmware        offset=0x1000 size=0x216f20
version         v1.0.0
device          ab158x / earbuds_ref_design
sections        3
  [0] src=0x001000 size=0x0e4000 dst=0x013000
  [1] src=0x0e5000 size=0x230000 dst=0x122000
  [2] src=0x315000 size=0x07a000 dst=0x401000
```

解压后总布局到 `0x38f000`，但容器本身只有约 2.19 MB；FOTA 暂存分区是 `0x004be000`、长度 `0x341000`，足够放整个容器，而不是解压后的镜像。

## 3. 加密与压缩

公开的 `ramikg/airoha-firmware-parser` 与本项目分析一致：

- `compression_type == 2`：从 `firmware_offset` 开始做 AES-128-CBC 解密，然后按 LZMA1-alone 解压。
- LZMA 头 13 字节：5 字节属性 + 8 字节解压后大小；Airoha 包常把大小字段写成实际值，Python 需要把它改成 `0xFFFFFFFFFFFFFFFF` 再解压。
- 默认 ATK key/IV 对测试样例有效，但对 Technics 包无效；Sony 也使用了自己的 key/IV。厂商 key 不在 App 中。
- 容器头没有加密 key 字段，也没有 RSA 公钥/签名。`INTEGRITY_VERIFY_INFO` 只是解压后 section 的 SHA-256。

### 只读探测结果

通过 SPP 发送 RACE `1027`（storage page read，payload `{0, page_count, addr_u32}`）可以读：

- 1.040：`0x004be000..0x007ff000`（FOTA 暂存分区，已擦除，全 `0xFF`）和
  `0x007ff000` 最后一页配置；`0x00000000`、`0x00001000`、`0x08000000`
  等地址返回 status 3。
- 1.030：`0x00000000..0x007ff000` 都可读，包括 bootloader 和当前运行镜像。
  `0x00000000` 与 `0x08000000` 是同一份 flash 的别名。
- 1.030：RACE `0x1680`（read address，payload `00 00 + u32 addr`）返回
  `status:u16 + address:u32 + value:u32`，可读 RAM。1.040 对该命令不回包。

key/IV 位于 bootloader 的 `0x0800BA88` 和 `0x0800BB62`，是两段 16 字节
ASCII 字符串，可直接用 `1027` 读出。降级到 1.030 并读取这两段即可恢复 key。

## 4. App 侧与设备侧的校验

App（Technics Audio Connect 5.0.1）：

- 下载后检查容器头 SHA-256（`SHA256(file[0x100:]) == file[0:32]`）。
- 检查服务器 XML 的 CRC32/大小。
- 不解析 TLV，不解密，不校验固件代码签名。
- 传输时把整个容器写入 FOTA 暂存分区，然后发 `7169` 完整性检查、`7185`/`7170` commit。

设备侧（从 FOTA 命令和实测推断）：

- Bootloader 解析 `BASIC_INFO`，按 `compression_type` 解密/解压。
- 按 MOVER_INFO 将 section 写到目标地址。
- `7169` 触发完整性检查，目标 SHA-256 应与 `INTEGRITY_VERIFY_INFO` 一致。
- 可能还有版本/防回滚/安全启动检查；当前没有足够信息确认。

这意味着：**即使绕过 App 的 SHA-256，设备仍可能因解密失败、section hash 不匹配或安全启动而拒绝。**

## 5. “魔改”可行性

### 5.1 直接改字节

不可行。固件 blob 是 AES-CBC 密文；改任意字节会导致对应明文块损坏，LZMA 解压失败。只改容器头 SHA-256 只能骗过 App，骗不过设备解密。

### 5.2 使用已恢复的 key/IV 重新打包

流程：

1. 从 `0x1000` 取密文，AES-128-CBC 解密。
2. 修正 LZMA 头的大小字段，LZMA 解压，得到按 MOVER_INFO 布局的镜像。
3. 修改目标 section（代码/资源/配置）。
4. 按原 section 边界重新 LZMA 压缩；更新 MOVER_INFO 的 `decompressed_size`/后续 `source_offset`（如果大小变化）。
5. 重新计算每个解压 section 的 SHA-256，写入 `INTEGRITY_VERIFY_INFO`。
6. 用厂商 key/IV 做 AES-CBC 加密，放回 `firmware_offset`。
7. 重建 TLV（`0x11` 的 size、`0x12`、`0x14`），重算容器头 `SHA256(file[0x100:])`。
8. 如需通过官方 App/服务器，还要重算 XML CRC32；直接用自己的 FOTA 工具则可跳过。

风险/未知：

- LZMA 压缩参数不必与厂商完全一致，只要设备能解压；但容器必须能放进 `0x341000` 的暂存分区。
- section 大小变化会改变解压布局；目标地址（`dest_offset`）不能随意改，否则 bootloader 可能写到错误分区。
- 设备可能校验版本号、防回滚计数器、芯片型号、NVDM 兼容标志。
- 没有硬件编程器/恢复手段时，失败的镜像可能让耳机无法进入 FOTA，直接变砖。
- 目前只验证了原厂 1.030/1.040 能正确解密，尚未验证修改后容器的设备端接受度。

### 5.3 不加密容器（compression_type=0/1）

Airoha 工具链支持 `NONE` 和 `LZMA`，但 Technics 设备是否接受非加密容器未知。即使接受，仍需正确的解压后镜像和 section hash；不建议在没有恢复手段时尝试。

### 5.4 更现实的方向

- 运行期 RACE 调参：EQ、ANC、提示音、按键、LE Audio 等，不需要改固件。
- 语音提示包（Voice Guidance）也是同一种加密容器；拿到 key 后也可以解密/重打包。
- 1.030 恢复了 `0x1680` RAM read 和完整 `1027` flash read，可继续用于离线分析；1.040 没有这些读接口。
- 修改固件仍属于高风险操作，优先做无写入的分析和校验。

## 6. 工具

`tools/fw_package.py` 可解析并校验容器：

```powershell
python tools/fw_package.py firmware/EAH-AZ100_SW1.040_market_release.bin --crc32 2be1eadc
```

用恢复出的 key/IV 解密：

```powershell
python tools/fw_package.py firmware/EAH-AZ100_SW1.040_market_release.bin `
  --decrypt --key 61736e793578747378627662367a6971 `
  --iv 6e7437396c773774706d64373071736f `
  --out work/az100.raw --extract work/az100_sections
```

`--extract` 会用 `INTEGRITY_VERIFY_INFO` 校验每个解压 section；校验时会按
`source_offset - firmware_offset` 取解压流中的数据。

## 7. 参考

- `ramikg/airoha-firmware-parser`：Airoha 容器格式、AES-CBC/LZMA 解密器、010 Editor 模板。
- Airoha AB1565/AB158x EVK 文档：FOTA Package Tool、`LZMA_AES`、SHA-256 integrity。
- 本项目 `docs/protocol.md`：RACE/FOTA 传输与校验命令。
