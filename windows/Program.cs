// SPDX-License-Identifier: AGPL-3.0-only
#nullable enable annotations
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

internal static class Program
{
    [STAThread]
    static void Main()
    {
        ApplicationConfiguration.Initialize();
        // Follow the Windows light/dark setting. Must run before any window is created.
        // Dark mode needs Windows 11; Windows 10 and High Contrast keep the classic look.
        // The setting is read at launch: restart the keypad after changing Windows' mode.
#pragma warning disable WFO5001
        Application.SetColorMode(SystemColorMode.System);
#pragma warning restore WFO5001
        Application.Run(new Keypad());
    }
}

internal sealed class Keypad : Form
{
    private static readonly string[] Actions={"Up","Down","Left","Right","Select","Back"};
    private int directionNode=2; // 2 = ext_key (firmware 0900), 3 = omc_keys (firmware 1500)
    private static readonly (int Node,int Code)[] Map={(2,108),(2,103),(2,106),(2,105),(0,28),(0,158)};
    private static readonly (string Name,uint Flag,int Left,int Right)[] Mods={
        ("Ctrl",2,0xA2,0xA3),("Alt",1,0xA4,0xA5),("Shift",4,0xA0,0xA1),("Win",8,0x5B,0x5C)
    };
    // Keys that need at least one modifier (otherwise normal typing would trigger the goggles).
    private static readonly Keys[] ModifiedKeys = new[]{Keys.Up,Keys.Down,Keys.Left,Keys.Right,Keys.Enter,Keys.Escape,Keys.Space,Keys.Back}
        .Concat(Enumerable.Range((int)Keys.A,26).Select(n=>(Keys)n))
        .Concat(Enumerable.Range((int)Keys.D0,10).Select(n=>(Keys)n)).ToArray();
    // Keys that can be used alone or with modifiers: the number pad (NumLock on) and F1-F11 (F12 is reserved by Windows).
    private static readonly Keys[] StandaloneKeys = Enumerable.Range((int)Keys.NumPad0,10).Select(n=>(Keys)n)
        .Concat(new[]{Keys.Multiply,Keys.Add,Keys.Subtract,Keys.Decimal,Keys.Divide})
        .Concat(Enumerable.Range((int)Keys.F1,11).Select(n=>(Keys)n)).ToArray();
    private static readonly string SettingsPath=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"DJI-N3-USB-Keypad","hotkeys.json");
    private readonly Button[] buttons=new Button[6];
    private readonly Button reconnect,editKeys;
    private readonly Control status=new Led {Dock=DockStyle.Fill, TabStop=false, AccessibleRole=AccessibleRole.Indicator};
    private readonly ToolTip tips=new();
    private readonly Dictionary<int,Binding> bindings=new();
    private readonly Dictionary<(uint Modifiers,uint Key),int> registered=new();
    private int nextId=100;
    private bool busy,editing,ready,changed;
    private string adb="";
    // No side bit means either side; the old hotkeys.json fields still deserialize.
    public sealed record Binding(uint Modifiers,uint Key,uint Left=0,uint Right=0);
    public sealed record Profile(int Version, Dictionary<string,Binding> Hotkeys);
    [DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int key);

    [DllImport("user32.dll",SetLastError=true)]
    [return:MarshalAs(UnmanagedType.Bool)]
    private static extern bool RegisterHotKey(IntPtr window,int id,uint modifiers,uint key);
    [DllImport("user32.dll",SetLastError=true)]
    [return:MarshalAs(UnmanagedType.Bool)]
    private static extern bool UnregisterHotKey(IntPtr window,int id);
    private const int WM_HOTKEY=0x0312;
    private Action<uint,uint>? captureRegistered;
    private sealed class ShortcutFilter(Func<Keys,bool> onKeyDown,Func<bool> isCapturing) : IMessageFilter
    {
        private Keys swallowRelease;
        public bool PreFilterMessage(ref Message m)
        {
            bool down=m.Msg is 0x0100 or 0x0104;
            bool up=m.Msg is 0x0101 or 0x0105;
            if(!down&&!up)return false;
            var key=(Keys)m.WParam.ToInt32();
            if(up && swallowRelease!=Keys.None && key==swallowRelease){swallowRelease=Keys.None;return true;}
            if(down && key==swallowRelease)return true;
            if(!down || !isCapturing())return false;
            if(onKeyDown(key)){swallowRelease=key;return true;}
            return false;
        }
    }
    private static bool ModifierDown(int key)=>(GetAsyncKeyState(key)&0x8000)!=0;
    private static Binding ReadChord(uint key,uint registeredMask=0)
    {
        uint mask=registeredMask,left=0,right=0;
        foreach(var mod in Mods){
            bool l=ModifierDown(mod.Left),r=ModifierDown(mod.Right);
            if(l||r)mask|=mod.Flag;
            if(l&&!r)left|=mod.Flag;
            if(r&&!l)right|=mod.Flag;
        }
        return new(mask,key,left,right);
    }
    private const uint NoRepeat=0x4000;

    public Keypad()
    {
        reconnect=NewButton("Check USB"); editKeys=NewButton("Hotkeys");
        Text="DJI Goggles N3 USB Keypad";
        // Window and taskbar icon, embedded in the EXE (see app.ico).
        using (var iconStream=typeof(Keypad).Assembly.GetManifestResourceStream("Keypad.Icon"))
            if(iconStream!=null)Icon=new Icon(iconStream);
        StartPosition=FormStartPosition.CenterScreen; ClientSize=new Size(382,306); MinimumSize=new Size(348,332);
        var grid=new TableLayoutPanel{Dock=DockStyle.Fill,Padding=new Padding(14),ColumnCount=3,RowCount=6};
        for(int i=0;i<3;i++)grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100f/3));
        for(int i=0;i<4;i++)grid.RowStyles.Add(new RowStyle(SizeType.Percent,25));
        grid.RowStyles.Add(new RowStyle(SizeType.Absolute,24));
        grid.RowStyles.Add(new RowStyle(SizeType.Absolute,44));
        Controls.Add(grid);
        (int Col,int Row)[] positions={(1,0),(1,2),(0,1),(2,1),(1,1),(0,3)};
        for(int i=0;i<Actions.Length;i++){
            int action=i; var b=buttons[i]=NewButton(Actions[i]); b.Enabled=false;
            if(i==4)b.Font=new Font(b.Font,FontStyle.Bold); // Select stands out, like the 5D button press
            b.Click+=async (_,_)=>await Act(action);
            grid.Controls.Add(b,positions[i].Col,positions[i].Row);
        }
        grid.Controls.Add(status,0,4); grid.SetColumnSpan(status,3);
        grid.Controls.Add(editKeys,0,5);
        grid.Controls.Add(reconnect,1,5); grid.SetColumnSpan(reconnect,2);
        SetStatus("USB not checked yet",LedGray);
        editKeys.Click+=(_,_)=>EditHotkeys(); reconnect.Click+=async (_,_)=>await Act(null);
        tips.SetToolTip(editKeys,"Assign keyboard shortcuts; saved when you close the keypad.");
        Shown+=async (_,_)=>{
            var warning=LoadHotkeys();
            if(warning.Length>0)MessageBox.Show(this,warning,"Saved hotkeys",MessageBoxButtons.OK,MessageBoxIcon.Warning);
            await Act(null);
        };
    }
    private void SetStatus(string message, Color color)
    {
        status.AccessibleName="USB status: "+message;
        tips.SetToolTip(status,message);
        status.ForeColor=color;
        status.Invalidate();
    }
    // Mid-tone status colors, readable on both light and dark windows.
    private static readonly Color LedGray=Color.FromArgb(128,128,128), LedAmber=Color.FromArgb(230,150,0),
        LedGreen=Color.FromArgb(0,170,70), LedRed=Color.FromArgb(220,50,50);
    /// <summary>Status light: a colored dot with a thin outline in the window's text color (visible on any theme).</summary>
    private sealed class Led : Control
    {
        public Led() { DoubleBuffered=true; ResizeRedraw=true; }
        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
            float d=12f*DeviceDpi/96f;
            float x=(Width-d)/2f,y=(Height-d)/2f;
            using var glow=new SolidBrush(Color.FromArgb(60,ForeColor));
            using var core=new SolidBrush(ForeColor);
            e.Graphics.FillEllipse(glow,x-2,y-2,d+4,d+4);
            e.Graphics.FillEllipse(core,x,y,d,d);
            using var outline=new Pen(Parent?.ForeColor ?? SystemColors.ControlText,1f);
            e.Graphics.DrawEllipse(outline,x,y,d,d);
        }
    }
    private static Button NewButton(string text)=>new(){Text=text,Dock=DockStyle.Fill,Margin=new Padding(6,4,6,4),UseVisualStyleBackColor=true};
    protected override void WndProc(ref Message m)
    {
        if(m.Msg==WM_HOTKEY){
            if(captureRegistered is not null){
                uint data=unchecked((uint)m.LParam.ToInt64());
                captureRegistered(data>>16,data&15u);
                return;
            }
            if(!editing && ready && !busy){
                int id=m.WParam.ToInt32();
                foreach(var pair in bindings){
                    var b=pair.Value;
                    if(registered.TryGetValue(Group(b),out int current) && current==id && SideMatches(b)){
                        _=Act(pair.Key);break;
                    }
                }
            }
            return;
        }
        base.WndProc(ref m);
    }
    private static bool SideMatches(Binding b)
    {
        foreach(var mod in Mods){
            if(((b.Left|b.Right)&mod.Flag)==0)continue;
            bool l=(GetAsyncKeyState(mod.Left)&0x8000)!=0, r=(GetAsyncKeyState(mod.Right)&0x8000)!=0;
            if((b.Left&mod.Flag)!=0 ? !l||r : !r||l)return false;
        }
        return true;
    }
    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        base.OnFormClosing(e);
        if(busy){e.Cancel=true; return;}
        if(e.Cancel)return;
        try{
            if(changed)WriteJson(SettingsPath,Snapshot());
        }catch(Exception ex) when(ex is IOException or UnauthorizedAccessException){
            if(e.CloseReason==CloseReason.UserClosing && MessageBox.Show(this,
                "Could not save all settings. Close anyway?\n\n"+ex.Message,"Settings",MessageBoxButtons.YesNo,MessageBoxIcon.Warning)==DialogResult.No)
                {e.Cancel=true; return;}
        }
        foreach(var id in registered.Values)UnregisterHotKey(Handle,id);
        registered.Clear();tips.Dispose();
    }
    private static void WriteJson<T>(string path,T data)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        string temp=path+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{
            File.WriteAllText(temp,JsonSerializer.Serialize(data,new JsonSerializerOptions{WriteIndented=true}));
            File.Move(temp,path,true);
        }finally{if(File.Exists(temp))File.Delete(temp);}
    }
    private static string ReadSmall(string filename)
    {
        using var input=File.OpenRead(filename);
        if(input.Length>65536)throw new InvalidDataException("The settings file is too large.");
        using var reader=new StreamReader(input);return reader.ReadToEnd();
    }
    private Dictionary<string,Binding> Snapshot()=>bindings.ToDictionary(x=>Actions[x.Key],x=>x.Value);
    private static (uint Modifiers,uint Key) Group(Binding b)=>(b.Modifiers,b.Key);
    private static bool Valid(Binding b)=>b.Modifiers<=15 &&
        ((b.Left|b.Right)&~b.Modifiers)==0 && (b.Left&b.Right)==0 &&
        (StandaloneKeys.Contains((Keys)b.Key) || (b.Modifiers>0 && ModifiedKeys.Contains((Keys)b.Key)));
    private static bool Overlap(Binding a,Binding b)=>Group(a)==Group(b) && ((a.Left&b.Right)|(a.Right&b.Left))==0;
    private static string Describe(Binding b)=>string.Join(" + ",Mods.Where(x=>(b.Modifiers&x.Flag)!=0).Select(x=>
        ((b.Left&x.Flag)!=0?"Left ":(b.Right&x.Flag)!=0?"Right ":"")+x.Name).Append(KeyName((Keys)b.Key)));
    private static string KeyName(Keys key)=>key switch{
        >=Keys.D0 and <=Keys.D9 => ((int)key-(int)Keys.D0).ToString(),
        >=Keys.NumPad0 and <=Keys.NumPad9 => "Num "+((int)key-(int)Keys.NumPad0),
        Keys.Multiply=>"Num *", Keys.Add=>"Num +", Keys.Subtract=>"Num -", Keys.Decimal=>"Num .", Keys.Divide=>"Num /",
        Keys.Back=>"Backspace", Keys.Escape=>"Esc",
        _=>key.ToString()};
    private bool ReplaceBindings(Dictionary<int,Binding> candidate,out string error)
    {
        var values=candidate.Values.ToArray();
        for(int i=0;i<values.Length;i++){
            if(!Valid(values[i])){error="That key needs Ctrl, Alt, Shift, or Win. Number pad keys and F1-F11 can be used alone.";return false;}
            for(int j=0;j<i;j++)if(Overlap(values[i],values[j])){
                error="These assignments overlap: "+Describe(values[i])+" and "+Describe(values[j])+".";return false;
            }
        }
        var required=values.Select(Group).Distinct().ToHashSet();
        var staged=new Dictionary<(uint Modifiers,uint Key),int>();
        foreach(var g in required){
            if(registered.ContainsKey(g))continue;
            if(nextId>=0xBFFF)nextId=100;
            while(registered.ContainsValue(nextId)||staged.ContainsValue(nextId))nextId++;
            int id=nextId++;
            if(!RegisterHotKey(Handle,id,g.Modifiers|NoRepeat,g.Key)){
                foreach(var n in staged.Values)UnregisterHotKey(Handle,n);
                error="Windows could not register "+Describe(values.First(x=>Group(x)==g))+". It may be reserved or in use. Previous shortcuts were kept.";
                return false;
            }
            staged[g]=id;
        }
        foreach(var g in registered.Keys.Where(g=>!required.Contains(g)).ToArray()){
            UnregisterHotKey(Handle,registered[g]);registered.Remove(g);
        }
        foreach(var pair in staged)registered[pair.Key]=pair.Value;
        bindings.Clear();foreach(var pair in candidate)bindings[pair.Key]=pair.Value;
        UpdateTips();error="";return true;
    }
    private void UpdateTips(){
        for(int i=0;i<buttons.Length;i++)tips.SetToolTip(buttons[i],bindings.TryGetValue(i,out var b)
            ? Actions[i]+": "+Describe(b):Actions[i]+": no hotkey");
    }
    private static Dictionary<int,Binding> Decode(Dictionary<string,Binding>? input)
    {
        if(input is null||input.Count>Actions.Length)throw new InvalidDataException("Invalid hotkey profile.");
        var result=new Dictionary<int,Binding>();
        foreach(var item in input){
            int action=Array.IndexOf(Actions,item.Key);
            if(action<0||item.Value is null||!Valid(item.Value))throw new InvalidDataException("Invalid hotkey entry: "+item.Key);
            result.Add(action,item.Value);
        }
        return result;
    }
    private string LoadHotkeys()
    {
        try{
            if(!File.Exists(SettingsPath)){UpdateTips();return "";}
            var parsed=Decode(JsonSerializer.Deserialize<Dictionary<string,Binding>>(ReadSmall(SettingsPath)));
            if(ReplaceBindings(parsed,out _))return "";
            var skipped=new List<string>();
            foreach(var entry in parsed){
                var trial=new Dictionary<int,Binding>(bindings){[entry.Key]=entry.Value};
                if(!ReplaceBindings(trial,out _))skipped.Add(Actions[entry.Key]+": "+Describe(entry.Value));
            }
            return "Some saved hotkeys could not be registered. Available shortcuts were restored; the saved file was not changed.\n\n"+string.Join("\n",skipped);
        }catch(Exception ex) when(ex is InvalidDataException || ex is IOException || ex is UnauthorizedAccessException || ex is JsonException){
            UpdateTips();return "Saved hotkeys could not be read. The keypad buttons still work.";
        }
    }
    /// <summary>
    /// One row per control: click its shortcut box and press the keys; it's saved right away.
    /// A shortcut already used by another control moves to this one.
    /// </summary>
    private void EditHotkeys()
    {
        if(busy||editing)return;editing=true;
        try{
            using var dialog=new Form{Text="Hotkeys",StartPosition=FormStartPosition.CenterParent,
                ClientSize=new Size(430,360),FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,ShowInTaskbar=false};
            var grid=new TableLayoutPanel{Dock=DockStyle.Fill,Padding=new Padding(12),ColumnCount=3,RowCount=Actions.Length+2};
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,64));
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            grid.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,72));
            for(int i=0;i<Actions.Length;i++)grid.RowStyles.Add(new RowStyle(SizeType.Absolute,36));
            grid.RowStyles.Add(new RowStyle(SizeType.Percent,100));
            grid.RowStyles.Add(new RowStyle(SizeType.Absolute,40));
            dialog.Controls.Add(grid);

            const string Help="Click a shortcut, then press the key or combination. Number pad keys (NumLock on) "
                +"and F1-F11 work alone; other keys need Ctrl, Alt, Shift, or Win. Left and right modifiers are kept apart.";
            var boxes=new Button[Actions.Length];
            var clears=new Button[Actions.Length];
            var hint=new Label{Dock=DockStyle.Fill,Text=Help,Padding=new Padding(0,8,0,0)};
            int capturing=-1;

            void ShowRows(){
                for(int i=0;i<Actions.Length;i++){
                    boxes[i].Text=i==capturing?"Press keys... (Esc cancels)":bindings.TryGetValue(i,out var b)?Describe(b):"Not set";
                    clears[i].Enabled=capturing<0 && bindings.ContainsKey(i);
                }
            }
            void Stop(){capturing=-1;captureRegistered=null;ShowRows();}
            void Save(Dictionary<int,Binding> model,string message){
                if(!ReplaceBindings(model,out var error)){MessageBox.Show(dialog,error,"Hotkeys",MessageBoxButtons.OK,MessageBoxIcon.Warning);return;}
                changed=true;hint.Text=message;
            }
            void Take(uint key,uint registeredMask=0){
                if(capturing<0)return;
                var b=ReadChord(key,registeredMask);
                if(!Valid(b)){hint.Text="That key needs Ctrl, Alt, Shift, or Win. Number pad keys and F1-F11 can be used alone.";return;}
                // A posted WM_HOTKEY can arrive after the modifiers are released. Never guess the side.
                if(registeredMask!=0 && ((b.Left|b.Right)&registeredMask)!=registeredMask){
                    hint.Text="Hold the modifier keys a little longer and press the shortcut again.";return;
                }
                int row=capturing;
                var model=new Dictionary<int,Binding>(bindings);
                var moved=model.Where(x=>x.Key!=row && Overlap(x.Value,b)).Select(x=>x.Key).ToArray();
                foreach(var k in moved)model.Remove(k);
                model[row]=b;
                Stop();
                Save(model,Actions[row]+": "+Describe(b)+(moved.Length>0?" (moved from "+string.Join(", ",moved.Select(k=>Actions[k]))+")":"")+".");
                ShowRows();
            }
            for(int i=0;i<Actions.Length;i++){
                int row=i;
                grid.Controls.Add(new Label{Text=Actions[i],Dock=DockStyle.Fill,TextAlign=ContentAlignment.MiddleLeft},0,i);
                var box=boxes[i]=NewButton("");
                box.TextAlign=ContentAlignment.MiddleLeft;
                box.Click+=(_,_)=>{
                    if(capturing==row){Stop();hint.Text=Help;return;}
                    capturing=row;captureRegistered=(key,mask)=>Take(key,mask);
                    hint.Text="Press the shortcut for "+Actions[row]+". Esc by itself cancels.";
                    box.Focus();ShowRows();
                };
                box.Leave+=(_,_)=>{if(capturing==row){Stop();hint.Text=Help;}};
                grid.Controls.Add(box,1,i);
                var clear=clears[i]=NewButton("Clear");
                clear.Click+=(_,_)=>{var model=new Dictionary<int,Binding>(bindings);model.Remove(row);Save(model,Actions[row]+": cleared.");ShowRows();};
                grid.Controls.Add(clear,2,i);
            }
            grid.Controls.Add(hint,0,Actions.Length);grid.SetColumnSpan(hint,3);

            var commands=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.RightToLeft,WrapContents=false,Margin=new Padding(0)};
            Button done=new(){Text="Done",AutoSize=true,DialogResult=DialogResult.OK,UseVisualStyleBackColor=true},
                export=new(){Text="Export...",AutoSize=true,UseVisualStyleBackColor=true},
                import=new(){Text="Import...",AutoSize=true,UseVisualStyleBackColor=true};
            commands.Controls.AddRange(new Control[]{done,export,import});
            grid.Controls.Add(commands,0,Actions.Length+1);grid.SetColumnSpan(commands,3);
            dialog.AcceptButton=done;

            var filter=new ShortcutFilter(key=>{
                if(key is Keys.ControlKey or Keys.ShiftKey or Keys.Menu or Keys.LControlKey or Keys.RControlKey
                    or Keys.LShiftKey or Keys.RShiftKey or Keys.LMenu or Keys.RMenu or Keys.LWin or Keys.RWin or Keys.NumLock)return false;
                if(key==Keys.Escape && ReadChord((uint)key).Modifiers==0){Stop();hint.Text=Help;return true;}
                Take((uint)key);return true;
            },()=>capturing>=0 && boxes[capturing].Focused);
            dialog.Deactivate+=(_,_)=>{if(capturing>=0){Stop();hint.Text=Help;}};
            import.Click+=(_,_)=>{
                using var file=new OpenFileDialog{Filter="Hotkey profile (*.json)|*.json",CheckFileExists=true};
                if(file.ShowDialog(dialog)!=DialogResult.OK)return;
                try{
                    var payload=ReadSmall(file.FileName);using var doc=JsonDocument.Parse(payload);
                    Dictionary<string,Binding>? map;
                    if(doc.RootElement.ValueKind==JsonValueKind.Object && doc.RootElement.TryGetProperty("Version",out _)){
                        var profile=JsonSerializer.Deserialize<Profile>(payload);
                        if(profile?.Version!=1)throw new InvalidDataException("Unsupported profile version.");
                        map=profile.Hotkeys;
                    }else map=JsonSerializer.Deserialize<Dictionary<string,Binding>>(payload);
                    var model=Decode(map);
                    if(MessageBox.Show(dialog,"Replace all current assignments with this profile?","Import hotkeys",MessageBoxButtons.YesNo,MessageBoxIcon.Question)==DialogResult.Yes){
                        Save(model,"Profile imported.");ShowRows();
                    }
                }catch(Exception ex) when(ex is InvalidDataException || ex is IOException || ex is UnauthorizedAccessException || ex is JsonException){MessageBox.Show(dialog,ex.Message,"Import failed",MessageBoxButtons.OK,MessageBoxIcon.Warning);}
            };
            export.Click+=(_,_)=>{
                using var file=new SaveFileDialog{Filter="Hotkey profile (*.json)|*.json",DefaultExt="json",AddExtension=true,FileName="DJI-N3-hotkeys.json",OverwritePrompt=true};
                if(file.ShowDialog(dialog)!=DialogResult.OK)return;
                if(string.Equals(Path.GetFullPath(file.FileName),SettingsPath,StringComparison.OrdinalIgnoreCase)){
                    MessageBox.Show(dialog,"Choose a different filename. This path is used for automatic saves.");return;
                }
                try{WriteJson(file.FileName,new Profile(1,Snapshot()));}
                catch(Exception ex) when(ex is IOException or UnauthorizedAccessException){MessageBox.Show(dialog,ex.Message,"Export failed",MessageBoxButtons.OK,MessageBoxIcon.Warning);}
            };
            ShowRows();
            Application.AddMessageFilter(filter);
            try{dialog.ShowDialog(this);}
            finally{captureRegistered=null;Application.RemoveMessageFilter(filter);}
        }finally{editing=false;}
    }
    private async Task Act(int? action)
    {
        if(busy)return;
        busy=true; ready=false; foreach(var b in buttons)b.Enabled=false;
        reconnect.Enabled=editKeys.Enabled=false;
        SetStatus(action is int i?"Sending "+Actions[i]+"...":"Checking USB...",LedAmber);
        try{
            if(adb.Length==0)adb=ExtractAdb();
            string serial=await Check();
            if(action is int a){
                var (mapNode,code)=Map[a];int node=mapNode==2?directionNode:mapNode;string dev=$"/dev/input/event{node}";
                await Run("-s",serial,"shell",$"sendevent {dev} 1 {code} 1 && {{ sendevent {dev} 0 0 0; r=$?; sendevent {dev} 1 {code} 0 && sendevent {dev} 0 0 0 && [ $r -eq 0 ]; }}");
            }
            ready=true;SetStatus(action is int j?Actions[j]+" sent":"USB ready",LedGreen);
        }catch(Exception ex){
            SetStatus("Not ready. Click Check USB.",LedRed);
            MessageBox.Show(this,ex.Message,Text,MessageBoxButtons.OK,MessageBoxIcon.Warning);
        }finally{foreach(var b in buttons)b.Enabled=ready;reconnect.Enabled=editKeys.Enabled=true;busy=false;}
    }
    private static string ExtractAdb()
    {
        using var data=typeof(Keypad).Assembly.GetManifestResourceStream("Keypad.AdbPayload")??throw new InvalidOperationException("ADB payload missing. Rebuild with the ADB build script.");
        using var zip=new ZipArchive(data);
        foreach(var name in new[]{"adb.exe","AdbWinApi.dll","AdbWinUsbApi.dll"})
            if(!zip.Entries.Any(e=>string.Equals(e.FullName,name,StringComparison.OrdinalIgnoreCase)))throw new InvalidDataException("ADB payload missing: "+name);
        var dir=Directory.CreateTempSubdirectory("DJI-N3-Keypad-");
        foreach(var entry in zip.Entries){
            if(entry.FullName!=entry.Name || entry.Name.Length==0 || entry.Name.Contains(':') || entry.Name is "." or "..")throw new InvalidDataException("Unexpected entry in the ADB payload.");
            entry.ExtractToFile(Path.Combine(dir.FullName,entry.Name));
        }
        return Path.Combine(dir.FullName,"adb.exe");
    }
    private async Task<string> Check()
    {
        var listing=await Run("devices");
        var connected=Regex.Matches(listing,@"(?m)^(\S+)[ \t]+device[ \t]*\r?$");
        if(connected.Count==0)throw new InvalidOperationException(listing.Contains("unauthorized")?"ADB is unauthorized for this PC.":"No ready ADB device. Connect powered-on goggles with ADB already enabled.");
        var serial=(await Run("-d","get-serialno")).Trim();
        if(!connected.Cast<Match>().Any(m=>m.Groups[1].Value==serial))throw new InvalidOperationException("ADB did not identify a ready USB device.");
        Task<string> Shell(string command)=>Run("-s",serial,"shell",command);
        if((await Shell("getprop ro.product.device")).Trim()!="e3t_zv300")
            throw new InvalidOperationException("Expected DJI Goggles N3 (e3t_zv300). No keypress sent.");
        var firmware=(await Shell("getprop dji.prop.external_version")).Trim();
        if(firmware!="01.00.09.00" && firmware!="01.00.15.00" && firmware!="01.00.1500")
            throw new InvalidOperationException($"Unsupported firmware: {(firmware.Length == 0 ? "(not reported)" : firmware)}. Expected V01.00.0900 or V01.00.1500. No keypress sent.");
        directionNode=firmware=="01.00.09.00"?2:3;
        if(!Regex.IsMatch(await Shell("id"),@"^uid=0\b"))throw new InvalidOperationException("An existing root ADB shell is required. Nothing was changed.");
        var map=(await Shell("cat /proc/bus/input/devices")).Replace("\r", "");
        bool Has(string name,string node)=>Regex.Split(map,@"\n\s*\n").Any(b=>Regex.IsMatch(b,$"(?m)^N: Name=\"{name}\"[ \\t]*$") && Regex.IsMatch(b,$@"(?m)^H: Handlers=[^\n]*\b{node}\b"));
        if(!Has("gpio_keys","event0")||!Has("ext_key","event2"))throw new InvalidOperationException("Input devices do not match the verified mapping. No keypress sent.");
        if(directionNode==3 && !Has("omc_keys","event3"))throw new InvalidOperationException("Input devices do not match the verified mapping for firmware 1500 (omc_keys on event3 not found). No keypress sent.");
        return serial;
    }
    private async Task<string> Run(params string[] args)
    {
        var info=new ProcessStartInfo(adb){UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Path.GetDirectoryName(adb)!,RedirectStandardOutput=true,RedirectStandardError=true};
        OwnedAdb.Configure(info);
        foreach(var a in args)info.ArgumentList.Add(a);
        using var process=Process.Start(info)??throw new InvalidOperationException("Could not start embedded ADB.");
        using var timeout=new CancellationTokenSource(TimeSpan.FromSeconds(10));
        var stdout=process.StandardOutput.ReadToEndAsync(timeout.Token);
        var stderr=process.StandardError.ReadToEndAsync(timeout.Token);
        try{
            await process.WaitForExitAsync(timeout.Token);
            var output=await stdout;var error=await stderr;
            if(process.ExitCode!=0)throw new InvalidOperationException(error.Trim().Length==0?"ADB command failed.":error.Trim());
            return output;
        }catch(OperationCanceledException){
            try{if(!process.HasExited)process.Kill();}catch(InvalidOperationException){}
            throw new InvalidOperationException("ADB timed out. Reconnect the goggles and click Check USB.");
        }
    }
}

// ADB may spawn a background server. Keep every child in a kill-on-close
// Windows job and never reuse the system-wide ADB endpoint.
internal static class OwnedAdb
{
    private static readonly Lazy<string> SocketSpec = new(CreateSession);

    internal static void Configure(ProcessStartInfo info)
    {
        info.Environment.Remove("ANDROID_ADB_SERVER_ADDRESS");
        info.Environment.Remove("ANDROID_ADB_SERVER_PORT");
        info.Environment["ADB_SERVER_SOCKET"] = SocketSpec.Value;
    }

    private static string CreateSession()
    {
        var listener = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        string socket;
        try
        {
            listener.Start();
            int port = ((System.Net.IPEndPoint)listener.LocalEndpoint).Port;
            socket = "tcp:" + port.ToString(System.Globalization.CultureInfo.InvariantCulture);
        }
        finally { listener.Stop(); }

        IntPtr job = CreateJobObjectW(IntPtr.Zero, IntPtr.Zero);
        if (job == IntPtr.Zero) throw JobError();
        var limits = new ExtendedLimits { Basic = new BasicLimits { Flags = 0x2000 } };
        if (!SetInformationJobObject(job, 9, ref limits, (uint)Marshal.SizeOf<ExtendedLimits>()) ||
            !AssignProcessToJobObject(job, GetCurrentProcess()))
        {
            var error = JobError();
            CloseHandle(job);
            throw error;
        }
        // The handle is non-inheritable. Leave it open until Windows exits the
        // keypad process; Windows then closes it and stops its ADB descendants.
        return socket;
    }

    private static InvalidOperationException JobError() => new(
        "Could not isolate the keypad's ADB processes. ADB was not started.",
        new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error()));

    [StructLayout(LayoutKind.Sequential)]
    private struct BasicLimits
    {
        public long ProcessTime, JobTime;
        public uint Flags;
        public UIntPtr MinWorkingSet, MaxWorkingSet;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass, SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IoCounters
    {
        public ulong Reads, Writes, Other, ReadBytes, WriteBytes, OtherBytes;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ExtendedLimits
    {
        public BasicLimits Basic;
        public IoCounters Io;
        public UIntPtr ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
    }

    [DllImport("kernel32.dll", ExactSpelling = true, SetLastError = true)]
    private static extern IntPtr CreateJobObjectW(IntPtr attributes, IntPtr name);
    [DllImport("kernel32.dll", ExactSpelling = true, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetInformationJobObject(IntPtr job, int infoClass, ref ExtendedLimits limits, uint size);
    [DllImport("kernel32.dll", ExactSpelling = true, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
    [DllImport("kernel32.dll", ExactSpelling = true)]
    private static extern IntPtr GetCurrentProcess();
    [DllImport("kernel32.dll", ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);
}
