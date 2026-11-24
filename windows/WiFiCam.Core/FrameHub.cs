namespace WiFiCam.Core;

public sealed record CameraFrame(byte[] Jpeg, int Width, int Height);

public sealed record FrameSnapshot(long Revision, CameraFrame? Frame);

public sealed class FrameHub
{
    private readonly object gate = new();
    private FrameSnapshot latest = new(0, null);
    private TaskCompletionSource changed = NewSignal();

    public FrameSnapshot Latest => Volatile.Read(ref latest);

    public void Publish(CameraFrame? frame)
    {
        lock (gate)
        {
            Volatile.Write(ref latest, new FrameSnapshot(latest.Revision + 1, frame));
            TaskCompletionSource previous = changed;
            changed = NewSignal();
            previous.TrySetResult();
        }
    }

    public async ValueTask<FrameSnapshot> WaitAfterAsync(long revision, CancellationToken cancellation)
    {
        while (true)
        {
            Task signal;
            lock (gate)
            {
                if (latest.Revision != revision) return latest;
                signal = changed.Task;
            }
            await signal.WaitAsync(cancellation);
        }
    }

    private static TaskCompletionSource NewSignal() => new(TaskCreationOptions.RunContinuationsAsynchronously);
}
