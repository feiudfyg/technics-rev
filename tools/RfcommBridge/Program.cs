// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

using System.Globalization;
using System.Runtime.InteropServices;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

// Usage:
//   RfcommBridge list  AA:BB:CC:DD:EE:FF
//   RfcommBridge bridge AA:BB:CC:DD:EE:FF [00000000-0000-0000-0099-AABBCCDDEEFF]
//
// The bridge keeps stdout for raw protocol bytes; diagnostics go to stderr.

const string DefaultUuid = "00000000-0000-0000-0099-AABBCCDDEEFF";

if (args.Length < 2)
{
    Console.Error.WriteLine("usage: RfcommBridge list <mac> | RfcommBridge bridge <mac> [uuid]");
    return 2;
}

ulong address = ulong.Parse(args[1].Replace(":", "").Replace("-", ""), NumberStyles.HexNumber);
var device = await BluetoothDevice.FromBluetoothAddressAsync(address);
if (device is null)
{
    Console.Error.WriteLine($"device not found: {args[1]}");
    return 3;
}

if (args[0].Equals("list", StringComparison.OrdinalIgnoreCase))
{
    var result = await device.GetRfcommServicesAsync(BluetoothCacheMode.Uncached);
    Console.Error.WriteLine($"device: {device.Name} {device.BluetoothAddress:X12} status={result.Error}");
    foreach (var s in result.Services)
    {
        Console.Error.WriteLine($"service: {s.ServiceId.Uuid} host={s.ConnectionHostName} port={s.ConnectionServiceName}");
    }
    return 0;
}

if (!args[0].Equals("bridge", StringComparison.OrdinalIgnoreCase))
{
    Console.Error.WriteLine("unknown command");
    return 2;
}

Guid uuid = Guid.Parse(args.Length >= 3 ? args[2] : DefaultUuid);
var serviceResult = await device.GetRfcommServicesForIdAsync(
    RfcommServiceId.FromUuid(uuid), BluetoothCacheMode.Uncached);
if (serviceResult.Error != BluetoothError.Success || serviceResult.Services.Count == 0)
{
    Console.Error.WriteLine($"service not found: {uuid} error={serviceResult.Error}");
    try
    {
        var all = await device.GetRfcommServicesAsync(BluetoothCacheMode.Uncached);
        foreach (var s in all.Services)
            Console.Error.WriteLine($"available: {s.ServiceId.Uuid}");
    }
    catch (Exception e)
    {
        Console.Error.WriteLine($"enumerate failed: {e.Message}");
    }
    return 4;
}

var service = serviceResult.Services[0];
var socket = new StreamSocket();
try
{
    await socket.ConnectAsync(service.ConnectionHostName, service.ConnectionServiceName,
        SocketProtectionLevel.BluetoothEncryptionAllowNullAuthentication);
}
catch (Exception e)
{
    Console.Error.WriteLine($"connect failed: {e.GetType().Name}: {e.Message}");
    return 5;
}
Console.Error.WriteLine($"connected: {device.Name} {device.BluetoothAddress:X12} {uuid}");

using var input = Console.OpenStandardInput();
using var output = Console.OpenStandardOutput();
using var cts = new CancellationTokenSource();

var toSocket = Task.Run(async () =>
{
    try
    {
        var buffer = new byte[8192];
        var writer = new DataWriter(socket.OutputStream);
        while (!cts.IsCancellationRequested)
        {
            int n = await input.ReadAsync(buffer, 0, buffer.Length, cts.Token);
            if (n <= 0) break;
            writer.WriteBytes(buffer.AsSpan(0, n).ToArray());
            await writer.StoreAsync();
            await writer.FlushAsync();
        }
    }
    catch (Exception e)
    {
        if (!cts.IsCancellationRequested) Console.Error.WriteLine($"stdin->bt: {e.Message}");
    }
    finally
    {
        cts.Cancel();
    }
});

var fromSocket = Task.Run(async () =>
{
    try
    {
        var reader = new DataReader(socket.InputStream) { InputStreamOptions = InputStreamOptions.Partial };
        while (!cts.IsCancellationRequested)
        {
            uint n = await reader.LoadAsync(4096);
            if (n == 0) break;
            var buffer = new byte[n];
            reader.ReadBytes(buffer);
            await output.WriteAsync(buffer, 0, buffer.Length, cts.Token);
            await output.FlushAsync(cts.Token);
        }
    }
    catch (Exception e)
    {
        if (!cts.IsCancellationRequested) Console.Error.WriteLine($"bt->stdout: {e.Message}");
    }
    finally
    {
        cts.Cancel();
    }
});

await Task.WhenAny(toSocket, fromSocket);
cts.Cancel();
try { socket.Dispose(); } catch { }
return 0;
