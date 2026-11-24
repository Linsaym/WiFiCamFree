using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using WiFiCam.Core;

namespace WiFiCam;

public partial class MainWindow : Window
{
    private const string SettingsHint = "Камера, разрешение и качество настраиваются на телефоне.";
    private readonly FrameHub frames = new();
    private readonly SemaphoreSlim switchGate = new(1);
    private readonly DispatcherTimer render;
    private readonly Stopwatch meter = Stopwatch.StartNew();
    private CancellationTokenSource? receiveCancellation;
    private Task receive = Task.CompletedTask;
    private Task<ObsRelay?> relay = Task.FromResult<ObsRelay?>(null);
    private bool closing;
    private bool closed;
    private bool decoding;
    private long renderedRevision = -1;
    private long meterRevision;
    private double measuredFps;

    public MainWindow()
    {
        InitializeComponent();
        SourceInitialized += (_, _) =>
        {
            const int useImmersiveDarkMode = 20;
            int enabled = 1;
            _ = DwmSetWindowAttribute(new WindowInteropHelper(this).Handle, useImmersiveDarkMode, ref enabled, sizeof(int));
        };
        render = new DispatcherTimer(DispatcherPriority.Render)
        {
            Interval = TimeSpan.FromMilliseconds(32)
        };
        render.Tick += DrawFrame;
        Loaded += (_, _) =>
        {
            render.Start();
            relay = StartRelayAsync();
            _ = SwitchAsync(null, connect: true);
        };
        Closing += OnClosing;
    }

    private async Task<ObsRelay?> StartRelayAsync()
    {
        try
        {
            ObsRelay result = await ObsRelay.StartAsync(frames);
            ObsButton.IsEnabled = !closing;
            return result;
        }
        catch (Exception error) when (error is IOException or InvalidOperationException or UnauthorizedAccessException)
        {
            Trace.TraceError(error.ToString());
            ObsStatus.Text = "Не удалось открыть локальный источник. Проверьте порт " + ObsRelay.Port + ".";
            return null;
        }
    }

    private async Task SwitchAsync(IPAddress? address, bool connect)
    {
        await switchGate.WaitAsync();
        try
        {
            await StopReceptionAsync();
            if (closing) return;
            AddressError.Visibility = Visibility.Collapsed;
            ResetPreview();
            DisconnectButton.IsEnabled = connect;
            if (!connect)
            {
                StatusText.Text = "Отключено";
                StatusDot.Fill = Brushes.SlateGray;
                DeviceText.Text = "Подключение остановлено";
                PreviewTitle.Text = "Ожидаем видео";
                PreviewHint.Text = "Найдите телефон или введите его IP-адрес.";
                return;
            }

            var source = new CancellationTokenSource();
            receiveCancellation = source;
            receive = Task.Run(() => new Connection(frames).RunAsync(address, value =>
                Dispatcher.BeginInvoke(() =>
                {
                    if (receiveCancellation == source && !closing) SetStatus(value);
                }), source.Token));
        }
        finally
        {
            switchGate.Release();
        }
    }

    private async Task StopReceptionAsync()
    {
        if (receiveCancellation is not { } source) return;
        receiveCancellation = null;
        await source.CancelAsync();
        try
        {
            await receive;
        }
        catch (Exception error)
        {
            Trace.TraceError(error.ToString());
        }
        finally
        {
            source.Dispose();
            frames.Publish(null);
        }
    }

    private void SetStatus(ConnectionStatus status)
    {
        StatusText.Text = status.State switch
        {
            ConnectionState.Searching => "Поиск телефона",
            ConnectionState.Connecting => "Подключение",
            ConnectionState.Streaming => "Видео идёт",
            _ => "Переподключение"
        };
        StatusDot.Fill = status.State == ConnectionState.Streaming
            ? (Brush)FindResource("Accent") : Brushes.SlateGray;
        DeviceText.Text = status.Address is null ? "Поиск в локальной сети…"
            : string.IsNullOrWhiteSpace(status.Name) ? status.Address.ToString() : $"{status.Name} · {status.Address}";
        PreviewTitle.Text = status.State == ConnectionState.Reconnecting ? "Связь прервалась" : "Ожидаем видео";
        PreviewHint.Text = status.State switch
        {
            ConnectionState.Reconnecting => "WiFiCam автоматически попробует подключиться снова.",
            ConnectionState.Connecting => "Ожидаем первый кадр с телефона.",
            _ => "Откройте WiFiCam на телефоне и начните трансляцию."
        };
    }

    private async void DrawFrame(object? sender, EventArgs e)
    {
        if (decoding || closing) return;
        FrameSnapshot update = frames.Latest;
        if (update.Revision == renderedRevision) return;
        renderedRevision = update.Revision;
        if (update.Frame is not { } frame)
        {
            ResetPreview();
            return;
        }

        CancellationTokenSource? session = receiveCancellation;
        decoding = true;
        try
        {
            BitmapSource bitmap = await Task.Run(() =>
            {
                using var input = new MemoryStream(frame.Jpeg, writable: false);
                BitmapFrame image = BitmapFrame.Create(input, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                image.Freeze();
                return image;
            });
            if (closing || session != receiveCancellation || frames.Latest.Frame is null) return;

            if (Preview.Source is null)
            {
                meterRevision = update.Revision;
                meter.Restart();
            }
            else if (meter.Elapsed.TotalSeconds >= 1)
            {
                measuredFps = (update.Revision - meterRevision) / meter.Elapsed.TotalSeconds;
                meterRevision = update.Revision;
                meter.Restart();
            }
            Preview.Source = bitmap;
            Placeholder.Visibility = Visibility.Collapsed;
            FrameInfo.Text = measuredFps > 0 ? $"{frame.Width} × {frame.Height}  ·  {measuredFps:F1} FPS"
                : $"{frame.Width} × {frame.Height}";
        }
        catch (Exception error) when (error is FileFormatException or NotSupportedException or IOException or COMException)
        {
            Trace.TraceWarning(error.Message);
        }
        finally
        {
            decoding = false;
        }
    }

    private void ResetPreview()
    {
        Preview.Source = null;
        Placeholder.Visibility = Visibility.Visible;
        FrameInfo.Text = SettingsHint;
        meterRevision = frames.Latest.Revision;
        measuredFps = 0;
        meter.Restart();
    }

    private async void OnAuto(object sender, RoutedEventArgs e) => await SwitchAsync(null, connect: true);

    private async void OnManual(object sender, RoutedEventArgs e) => await ConnectByAddressAsync();

    private async void OnAddressKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Enter) return;
        e.Handled = true;
        await ConnectByAddressAsync();
    }

    private async Task ConnectByAddressAsync()
    {
        string input = AddressInput.Text.Trim();
        if (!IPAddress.TryParse(input, out IPAddress? address) || address.AddressFamily != AddressFamily.InterNetwork
            || address.ToString() != input
            || address.Equals(IPAddress.Any) || address.Equals(IPAddress.Broadcast) || address.GetAddressBytes()[0] >= 224)
        {
            AddressError.Visibility = Visibility.Visible;
            AddressInput.Focus();
            return;
        }
        await SwitchAsync(address, connect: true);
    }

    private async void OnDisconnect(object sender, RoutedEventArgs e) => await SwitchAsync(null, connect: false);

    private void OnCopyObs(object sender, RoutedEventArgs e)
    {
        try
        {
            Clipboard.SetText(ObsRelay.Url);
            ObsStatus.Text = "URL скопирован";
        }
        catch (COMException)
        {
            ObsStatus.Text = ObsRelay.Url;
        }
    }

    private async void OnClosing(object? sender, CancelEventArgs e)
    {
        if (closed) return;
        e.Cancel = true;
        if (closing) return;
        closing = true;
        render.Stop();
        await Dispatcher.Yield();
        await switchGate.WaitAsync();
        try
        {
            await StopReceptionAsync();
            if (await relay is { } output) await output.DisposeAsync();
        }
        finally
        {
            switchGate.Release();
            closed = true;
            Close();
        }
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(nint window, int attribute, ref int value, int size);
}
