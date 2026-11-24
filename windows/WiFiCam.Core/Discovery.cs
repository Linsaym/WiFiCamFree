using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.Json;

namespace WiFiCam.Core;

public sealed record Phone(Guid Id, string Name, IPAddress Address);

public static class Discovery
{
    public const int Port = 47471;
    private static readonly byte[] Request = "WIFICAM_DISCOVER/1"u8.ToArray();
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public static async Task<Phone?> FindAsync(Guid? requiredId, CancellationToken cancellation)
    {
        using var socket = new UdpClient(new IPEndPoint(IPAddress.Any, 0)) { EnableBroadcast = true };
        using var window = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        window.CancelAfter(TimeSpan.FromSeconds(1.2));
        try
        {
            foreach (IPAddress address in Broadcasts())
            {
                try
                {
                    await socket.SendAsync(Request, new IPEndPoint(address, Port), window.Token);
                }
                catch (SocketException)
                {
                    // An adapter can go offline while interfaces are being enumerated.
                }
            }
            while (true)
            {
                UdpReceiveResult result = await socket.ReceiveAsync(window.Token);
                if (result.RemoteEndPoint.Port != Port || result.Buffer.Length > 768) continue;
                Advertisement? announcement;
                try
                {
                    announcement = JsonSerializer.Deserialize<Advertisement>(result.Buffer, Json);
                }
                catch (JsonException)
                {
                    continue;
                }
                if (announcement is { Service: "wificam", Version: 1, Port: MjpegClient.Port }
                    && Guid.TryParse(announcement.Id, out Guid id)
                    && (requiredId is null || requiredId == id))
                {
                    string name = string.IsNullOrWhiteSpace(announcement.Name) ? "Android"
                        : new string(announcement.Name.Where(character => !char.IsControl(character)).Take(80).ToArray());
                    return new Phone(id, name, result.RemoteEndPoint.Address);
                }
            }
        }
        catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
        {
            return null;
        }
        catch (SocketException)
        {
            return null;
        }
    }

    private static HashSet<IPAddress> Broadcasts()
    {
        HashSet<IPAddress> addresses = [IPAddress.Broadcast];
        foreach (NetworkInterface adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up ||
                adapter.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
            foreach (UnicastIPAddressInformation local in adapter.GetIPProperties().UnicastAddresses)
            {
                if (local.Address.AddressFamily != AddressFamily.InterNetwork || local.PrefixLength >= 31) continue;
                byte[] address = local.Address.GetAddressBytes();
                byte[] mask = local.IPv4Mask.GetAddressBytes();
                for (int index = 0; index < address.Length; index++) address[index] |= (byte)~mask[index];
                addresses.Add(new IPAddress(address));
            }
        }
        return addresses;
    }

    private sealed record Advertisement(string Service, int Version, string Id, string Name, int Port);
}
