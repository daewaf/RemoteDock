using System.Net;
using System.Net.NetworkInformation;
using System.Text.Json;

namespace RemoteDock.Desktop;

internal sealed partial class ConsoleForm
{
    private NetworkInterface? trafficInterface;
    private long lastSampleTime, lastSent, lastReceived;

    private void InstallTrafficMonitor()
    {
        var clock = new System.Windows.Forms.Timer { Interval = 1000 };
        clock.Tick += (_,_) => SampleTraffic();
        Shown += (_,_) => clock.Start();
        FormClosed += (_,_) => clock.Dispose();
    }

    private void ResetTrafficMonitor()
    {
        peerReachable = null;
        trafficInterface = null;
        lastSampleTime = 0;
        SampleTraffic();
    }

    private void SampleTraffic()
    {
        long? tx = null, rx = null;
        if (active != null && !ending && IPAddress.TryParse(local.Text, out var localIp)) {
            try {
                trafficInterface ??= NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(adapter =>
                    adapter.OperationalStatus == OperationalStatus.Up &&
                    adapter.GetIPProperties().UnicastAddresses.Any(entry => entry.Address.Equals(localIp)));
                if (trafficInterface != null) {
                    var stats = trafficInterface.GetIPStatistics();
                    var now = Environment.TickCount64;
                    long elapsed = now - lastSampleTime;
                    if (lastSampleTime != 0 && elapsed > 0 && elapsed <= 5000 &&
                        stats.BytesSent >= lastSent && stats.BytesReceived >= lastReceived) {
                        tx = (stats.BytesSent-lastSent)*1000/elapsed;
                        rx = (stats.BytesReceived-lastReceived)*1000/elapsed;
                    }
                    lastSent = stats.BytesSent;
                    lastReceived = stats.BytesReceived;
                    lastSampleTime = now;
                }
            } catch (NetworkInformationException) {
                trafficInterface = null;
                lastSampleTime = 0;
            }
        }
        if (!ready || IsDisposed || surface.IsDisposed) return;
        var link = active == null || ending ? "off" : peerReachable switch {
            true => "online", false => "unreachable", _ => "checking"
        };
        surface.CoreWebView2.PostWebMessageAsJson(JsonSerializer.Serialize(new {kind="traffic",link,tx,rx}));
    }
}
