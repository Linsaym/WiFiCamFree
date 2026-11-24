using System.Net;
using System.Net.Sockets;

namespace WiFiCam.Core;

public enum ConnectionState { Searching, Connecting, Streaming, Reconnecting }

public sealed record ConnectionStatus(ConnectionState State, IPAddress? Address, string? Name);

public sealed class Connection(FrameHub frames)
{
    public async Task RunAsync(IPAddress? manualAddress, Action<ConnectionStatus> status,
        CancellationToken cancellation)
    {
        using var receiver = new MjpegClient();
        Phone? phone = null;
        int failures = 0;
        try
        {
            while (true)
            {
                cancellation.ThrowIfCancellationRequested();
                if (manualAddress is null && (phone is null || failures > 0))
                {
                    status(new(phone is null ? ConnectionState.Searching : ConnectionState.Reconnecting,
                        phone?.Address, phone?.Name));
                    phone = await Discovery.FindAsync(phone?.Id, cancellation) ?? phone;
                }

                IPAddress? address = manualAddress ?? phone?.Address;
                if (address is null)
                {
                    await Task.Delay(300, cancellation);
                    continue;
                }

                status(new(failures == 0 ? ConnectionState.Connecting : ConnectionState.Reconnecting, address, phone?.Name));
                bool playing = false;
                try
                {
                    await receiver.ReceiveAsync(address, frame =>
                    {
                        frames.Publish(frame);
                        if (playing) return;
                        playing = true;
                        failures = 0;
                        status(new(ConnectionState.Streaming, address, phone?.Name));
                    }, cancellation);
                }
                catch (Exception error) when (error is HttpRequestException or IOException or SocketException or InvalidDataException)
                {
                    frames.Publish(null);
                    failures++;
                    status(new(ConnectionState.Reconnecting, address, phone?.Name));
                    await Task.Delay(TimeSpan.FromMilliseconds(Math.Min(700 * failures, 2500)), cancellation);
                }
            }
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested)
        {
            // Disconnecting is part of the normal lifecycle.
        }
        finally
        {
            frames.Publish(null);
        }
    }
}
