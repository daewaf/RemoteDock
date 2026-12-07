using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace RemoteDock.Desktop;

internal sealed class DesktopPreview
{
    private readonly object gate = new();
    private long capturedAt;
    private byte[]? last;

    [DllImport("user32.dll")] private static extern IntPtr GetDC(IntPtr window);
    [DllImport("user32.dll")] private static extern int ReleaseDC(IntPtr window, IntPtr dc);
    [DllImport("gdi32.dll")] private static extern int SetStretchBltMode(IntPtr dc, int mode);
    [DllImport("gdi32.dll")] private static extern bool StretchBlt(IntPtr dest, int x, int y, int width, int height,
        IntPtr source, int sourceX, int sourceY, int sourceWidth, int sourceHeight, uint rasterOperation);

    public byte[]? Capture()
    {
        lock (gate) {
            var now = Environment.TickCount64;
            if (last != null && now - capturedAt < 800) return last;
            last = null;
            if (Screen.PrimaryScreen is not { } screen) return null;
            var bounds = screen.Bounds;
            double scale = Math.Min(1,Math.Min(480.0 / bounds.Width,270.0 / bounds.Height));
            using var bitmap = new Bitmap(Math.Max(1,(int)Math.Round(bounds.Width*scale)),
                Math.Max(1,(int)Math.Round(bounds.Height*scale)),PixelFormat.Format24bppRgb);
            var source = GetDC(IntPtr.Zero);
            if (source == IntPtr.Zero) return null;
            try {
                using var graphics = Graphics.FromImage(bitmap);
                var dest = graphics.GetHdc();
                try {
                    SetStretchBltMode(dest,4); // HALFTONE
                    if (!StretchBlt(dest,0,0,bitmap.Width,bitmap.Height,source,bounds.Left,bounds.Top,
                        bounds.Width,bounds.Height,0x00CC0020)) return null;
                } finally { graphics.ReleaseHdc(dest); }
            } finally { ReleaseDC(IntPtr.Zero,source); }
            using var output = new MemoryStream();
            bitmap.Save(output,ImageFormat.Jpeg);
            last = output.ToArray(); capturedAt = now;
            return last;
        }
    }
}
