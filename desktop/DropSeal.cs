using System.Drawing.Drawing2D;
using System.Reflection;
using Microsoft.Win32;

namespace RemoteDock.Desktop;

internal sealed class DropSeal : Form
{
    private readonly Bitmap idle, over;
    private readonly Action<string[]> send;
    private readonly Action pick;
    private Point? origin;
    private Point start;
    private bool moved, hover;
    internal int? Percent { get; set; }
    protected override bool ShowWithoutActivation => true;
    internal DropSeal(Action<string[]> send, Action pick)
    {
        this.send = send; this.pick = pick;
        idle = ReadBitmap("idle.png"); over = ReadBitmap("over.png");
        Text = "同步圆章 · 拖入文件发送";
        FormBorderStyle = FormBorderStyle.None; ShowInTaskbar = false; TopMost = true;
        StartPosition = FormStartPosition.Manual; DoubleBuffered = true; AllowDrop = true;
        ControlBox=false; MinimizeBox=false; MaximizeBox=false; AutoScaleMode=AutoScaleMode.None;
        MaximumSize=new Size(84,84); Size=MaximumSize;
        var area = Screen.PrimaryScreen!.WorkingArea;
        using var key = Registry.CurrentUser.OpenSubKey(@"Software\RemoteDock\Seal");
        var saved = new Point((int?)key?.GetValue("X") ?? area.Right-108,(int?)key?.GetValue("Y") ?? area.Top+area.Height/2);
        Location = Clamp(saved);
        using var path = new GraphicsPath(); path.AddEllipse(5,5,74,75); Region = new Region(path);
        DragEnter += Dragging; DragOver += Dragging;
        DragLeave += (_,_)=>{hover=false;Invalidate();};
        DragDrop += (_,e)=>{hover=false;Invalidate();if(e.Data?.GetData(DataFormats.FileDrop) is string[] paths) send(paths);};
    }
    private static Bitmap ReadBitmap(string name)
    {
        using var stream=Assembly.GetExecutingAssembly().GetManifestResourceStream("Workbench."+name)!;
        using var img=new Bitmap(stream);return new Bitmap(img);
    }
    private void Dragging(object? sender, DragEventArgs e)
    {
        hover=e.Data?.GetDataPresent(DataFormats.FileDrop)==true && (e.AllowedEffect & DragDropEffects.Copy)!=0;
        e.Effect=hover?DragDropEffects.Copy:DragDropEffects.None;Invalidate();
    }
    private Point Clamp(Point p)
    {
        var r=Screen.FromPoint(p).WorkingArea;
        return new Point(Math.Clamp(p.X,r.Left,Math.Max(r.Left,r.Right-Width)),Math.Clamp(p.Y,r.Top,Math.Max(r.Top,r.Bottom-Height)));
    }
    protected override void OnPaint(PaintEventArgs e)
    {
        e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
        e.Graphics.InterpolationMode=InterpolationMode.HighQualityBicubic;
        e.Graphics.DrawImage(hover?over:idle,new Rectangle(0,0,84,84));
        if(!hover && Percent is int n && n>0){
            using var pen=new Pen(Color.FromArgb(200,244,89),3.4f);
            e.Graphics.DrawArc(pen,9.2f,8.2f,65.6f,65.6f,-90,n*3.6f);
        }
    }
    protected override void OnMouseDown(MouseEventArgs e)
    {
        if(e.Button!=MouseButtons.Left)return;
        origin=Cursor.Position; start=Location;moved=false;Capture=true;
    }
    protected override void OnMouseMove(MouseEventArgs e)
    {
        if(origin is not Point o)return;
        var p=Cursor.Position;var dx=p.X-o.X;var dy=p.Y-o.Y;
        moved |= Math.Abs(dx)+Math.Abs(dy)>SystemInformation.DragSize.Width;
        if(moved)Location=Clamp(new Point(start.X+dx,start.Y+dy));
    }
    protected override void OnMouseUp(MouseEventArgs e)
    {
        if(origin==null)return;
        origin=null;Capture=false;
        if(!moved){pick();return;}
        using var key=Registry.CurrentUser.CreateSubKey(@"Software\RemoteDock\Seal");
        key.SetValue("X",Left);key.SetValue("Y",Top);
    }
    protected override void Dispose(bool disposing){if(disposing){idle.Dispose();over.Dispose();}base.Dispose(disposing);}
}
