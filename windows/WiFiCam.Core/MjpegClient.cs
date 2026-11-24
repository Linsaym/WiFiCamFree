using System.Globalization;
using System.Net;
using System.Text;

namespace WiFiCam.Core;

public sealed class MjpegClient : IDisposable
{
    public const int Port = 47472;
    private const int MaxJpegBytes = 4 * 1024 * 1024;
    private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(4);
    private readonly HttpClient http = new(new SocketsHttpHandler { UseProxy = false, AllowAutoRedirect = false })
    {
        Timeout = System.Threading.Timeout.InfiniteTimeSpan
    };

    public async Task ReceiveAsync(IPAddress address, Action<CameraFrame> publish, CancellationToken cancellation)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        try
        {
            deadline.CancelAfter(Timeout);
            using HttpResponseMessage response = await http.GetAsync(new Uri($"http://{address}:{Port}/v1/stream"),
                HttpCompletionOption.ResponseHeadersRead, deadline.Token);
            response.EnsureSuccessStatusCode();
            if (response.Content.Headers.ContentType?.MediaType != "multipart/x-mixed-replace"
                || response.Content.Headers.ContentType.Parameters
                    .FirstOrDefault(item => item.Name == "boundary")?.Value?.Trim('"') != "wificam")
                throw new InvalidDataException("Неподдерживаемый формат потока");

            await using Stream body = await response.Content.ReadAsStreamAsync(deadline.Token);
            var reader = new MultipartReader(body);
            while (true)
            {
                deadline.CancelAfter(Timeout);
                CameraFrame frame = await reader.ReadFrameAsync(deadline.Token);
                publish(frame);
            }
        }
        catch (OperationCanceledException error) when (!cancellation.IsCancellationRequested)
        {
            throw new IOException("Тайм-аут ожидания кадров", error);
        }
    }

    public void Dispose() => http.Dispose();

    private sealed class MultipartReader(Stream body)
    {
        private readonly byte[] buffer = new byte[64 * 1024];
        private readonly byte[] header = new byte[512];
        private int offset;
        private int available;

        public async ValueTask<CameraFrame> ReadFrameAsync(CancellationToken cancellation)
        {
            string boundary = await ReadLineAsync(cancellation);
            if (boundary.Length == 0) boundary = await ReadLineAsync(cancellation);
            if (boundary != "--wificam") throw new InvalidDataException("Неверная граница кадра");

            int length = 0;
            bool isJpeg = false;
            for (int index = 0; ; index++)
            {
                if (index >= 8) throw new InvalidDataException("Слишком много заголовков кадра");
                string line = await ReadLineAsync(cancellation);
                if (line.Length == 0) break;
                int colon = line.IndexOf(':');
                if (colon < 0) throw new InvalidDataException("Неверный заголовок кадра");
                string value = line[(colon + 1)..].Trim();
                if (line[..colon].Equals("Content-Type", StringComparison.OrdinalIgnoreCase))
                    isJpeg = value.Equals("image/jpeg", StringComparison.OrdinalIgnoreCase);
                if (line[..colon].Equals("Content-Length", StringComparison.OrdinalIgnoreCase))
                    int.TryParse(value, NumberStyles.None, CultureInfo.InvariantCulture, out length);
            }
            if (!isJpeg || length is < 4 or > MaxJpegBytes) throw new InvalidDataException("Неверный размер или тип кадра");
            byte[] jpeg = GC.AllocateUninitializedArray<byte>(length);
            int buffered = Math.Min(length, available - offset);
            buffer.AsSpan(offset, buffered).CopyTo(jpeg);
            offset += buffered;
            await body.ReadExactlyAsync(jpeg.AsMemory(buffered), cancellation);
            return ParseJpeg(jpeg);
        }

        private async ValueTask<string> ReadLineAsync(CancellationToken cancellation)
        {
            for (int length = 0; length < header.Length; length++)
            {
                if (offset == available)
                {
                    available = await body.ReadAsync(buffer, cancellation);
                    offset = 0;
                    if (available == 0) throw new EndOfStreamException();
                }

                byte value = buffer[offset++];
                if (value == '\n')
                {
                    int end = length > 0 && header[length - 1] == '\r' ? length - 1 : length;
                    return Encoding.ASCII.GetString(header, 0, end);
                }
                header[length] = value;
            }
            throw new InvalidDataException("Заголовок кадра слишком длинный");
        }
    }

    private static CameraFrame ParseJpeg(byte[] jpeg)
    {
        if (jpeg[0] == 0xff && jpeg[1] == 0xd8 && jpeg[^2] == 0xff && jpeg[^1] == 0xd9)
        {
            for (int position = 2; position + 4 < jpeg.Length;)
            {
                if (jpeg[position++] != 0xff) break;
                if (jpeg[position] == 0xff) continue;
                byte marker = jpeg[position++];
                if (marker is 0xda or 0xd9) break;
                int size = (jpeg[position] << 8) | jpeg[position + 1];
                if (size < 2 || position + size > jpeg.Length) break;
                if (size >= 8 && marker is 0xc0 or 0xc1 or 0xc2)
                {
                    int height = (jpeg[position + 3] << 8) | jpeg[position + 4];
                    int width = (jpeg[position + 5] << 8) | jpeg[position + 6];
                    if (width is > 0 and <= 2048 && height is > 0 and <= 2048)
                        return new CameraFrame(jpeg, width, height);
                    break;
                }
                position += size;
            }
        }
        throw new InvalidDataException("Повреждённый JPEG или неподдерживаемое разрешение");
    }
}
