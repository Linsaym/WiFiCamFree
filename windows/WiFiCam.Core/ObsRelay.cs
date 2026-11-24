using System.Net;
using System.Net.WebSockets;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

namespace WiFiCam.Core;

public sealed class ObsRelay : IAsyncDisposable
{
    public const int Port = 47473;
    public const string Url = "http://127.0.0.1:47473/";
    private const string Page = """
        <!doctype html>
        <html lang="ru">
        <meta charset="utf-8">
        <title>WiFiCam</title>
        <style>
            html,body { width:100%; height:100%; margin:0; overflow:hidden; background:#000; }
            canvas { display:block; width:100%; height:100%; }
        </style>
        <canvas aria-label="WiFiCam"></canvas>
        <script src="/camera.js" defer></script>
        </html>
        """;

    private const string Script = """
        const canvas = document.querySelector("canvas");
        const context = canvas.getContext("2d", {alpha:false});
        let latest = null;
        let painting = false;
        let generation = 0;

        async function paint() {
            if (painting) return;
            painting = true;
            try {
                while (latest !== null) {
                    const bytes = latest;
                    latest = null;
                    const current = generation;
                    if (!bytes.byteLength) {
                        context.clearRect(0, 0, canvas.width, canvas.height);
                        continue;
                    }
                    try {
                        const bitmap = await createImageBitmap(new Blob([bytes], {type:"image/jpeg"}));
                        if (current === generation) {
                            const scale = devicePixelRatio;
                            const width = Math.round(canvas.clientWidth * scale);
                            const height = Math.round(canvas.clientHeight * scale);
                            if (canvas.width !== width) canvas.width = width;
                            if (canvas.height !== height) canvas.height = height;
                            const fit = Math.min(width / bitmap.width, height / bitmap.height);
                            const w = bitmap.width * fit, h = bitmap.height * fit;
                            context.clearRect(0, 0, width, height);
                            context.drawImage(bitmap, (width-w)/2, (height-h)/2, w, h);
                        }
                        bitmap.close();
                    } catch {}
                }
            } finally {
                painting = false;
            }
        }

        function connect() {
            const socket = new WebSocket("ws://" + location.host + "/ws");
            socket.binaryType = "arraybuffer";
            socket.onmessage = event => {
                latest = event.data;
                void paint();
            };
            socket.onclose = () => {
                generation++;
                latest = new ArrayBuffer(0);
                void paint();
                setTimeout(connect, 1000);
            };
        }

        connect();
        """;

    private readonly WebApplication application;

    private ObsRelay(WebApplication application) => this.application = application;

    public static async Task<ObsRelay> StartAsync(FrameHub frames, CancellationToken cancellation = default)
    {
        var builder = WebApplication.CreateSlimBuilder(new WebApplicationOptions { Args = [] });
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.AddServerHeader = false;
            options.Listen(IPAddress.Loopback, Port);
            options.Limits.MaxConcurrentUpgradedConnections = 16;
        });
        WebApplication app = builder.Build();
        app.Use(async (context, next) =>
        {
            if (context.Request.Host.Host != "127.0.0.1")
            {
                context.Response.StatusCode = StatusCodes.Status400BadRequest;
                return;
            }
            context.Response.Headers.CacheControl = "no-store";
            context.Response.Headers.ContentSecurityPolicy =
                "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src ws://127.0.0.1:47473";
            await next(context);
        });
        app.UseWebSockets(new WebSocketOptions { AllowedOrigins = { Url.TrimEnd('/') } });
        app.MapGet("/", () => Results.Content(Page, "text/html; charset=utf-8"));
        app.MapGet("/camera.js", () => Results.Text(Script, "text/javascript"));
        app.MapGet("/ws", context => SendFramesAsync(context, frames));
        try
        {
            await app.StartAsync(cancellation);
            return new ObsRelay(app);
        }
        catch
        {
            await app.DisposeAsync();
            throw;
        }
    }

    private static async Task SendFramesAsync(HttpContext context, FrameHub frames)
    {
        if (!context.WebSockets.IsWebSocketRequest)
        {
            context.Response.StatusCode = StatusCodes.Status400BadRequest;
            return;
        }

        using WebSocket socket = await context.WebSockets.AcceptWebSocketAsync();
        using var closed = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted);
        Task reader = ObserveCloseAsync(socket, closed);
        try
        {
            long seen = -1;
            while (!closed.IsCancellationRequested)
            {
                FrameSnapshot update = await frames.WaitAfterAsync(seen, closed.Token);
                seen = update.Revision;
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(closed.Token);
                deadline.CancelAfter(TimeSpan.FromSeconds(3));
                ReadOnlyMemory<byte> jpeg = update.Frame?.Jpeg ?? ReadOnlyMemory<byte>.Empty;
                await socket.SendAsync(jpeg, WebSocketMessageType.Binary, true, deadline.Token);
            }
        }
        catch (Exception error) when (error is OperationCanceledException or WebSocketException or IOException)
        {
            // A stalled or closed browser releases its subscription.
        }
        finally
        {
            await closed.CancelAsync();
            socket.Abort();
            await reader;
        }
    }

    private static async Task ObserveCloseAsync(WebSocket socket, CancellationTokenSource closed)
    {
        try
        {
            var buffer = new byte[64];
            await socket.ReceiveAsync(buffer.AsMemory(), closed.Token);
        }
        catch (Exception error) when (error is OperationCanceledException or WebSocketException or IOException)
        {
        }
        finally
        {
            await closed.CancelAsync();
        }
    }

    public async ValueTask DisposeAsync()
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(2));
        try
        {
            await application.StopAsync(deadline.Token);
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested)
        {
        }
        finally
        {
            await application.DisposeAsync();
        }
    }
}
