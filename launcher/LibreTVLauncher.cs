using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace LibreTVLauncher
{
    static class Program
    {
        private const string MutexName = "LibreTV_Launcher_SingleInstance_8080";

        [STAThread]
        static void Main()
        {
            bool createdNew;
            using (var mutex = new Mutex(true, MutexName, out createdNew))
            {
                if (!createdNew)
                {
                    MessageBox.Show(
                        "LibreTV 托盘程序已在运行，请在屏幕右下角系统托盘图标中操作。",
                        "LibreTV",
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Information
                    );
                    return;
                }

                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.Run(new TrayAppContext());
            }
        }
    }

    class TrayAppContext : ApplicationContext
    {
        private const int Port = 8080;
        private const string RunRegPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
        private const string RunRegName = "LibreTVLauncher";

        private readonly string _baseDir;
        private readonly string _logPath;
        private readonly string _nextBinPath;

        private readonly NotifyIcon _trayIcon;
        private readonly Icon _iconRunning;
        private readonly Icon _iconStopped;

        private readonly ToolStripMenuItem _statusItem;
        private readonly ToolStripMenuItem _startItem;
        private readonly ToolStripMenuItem _stopItem;
        private readonly ToolStripMenuItem _restartItem;
        private readonly ToolStripMenuItem _openWebItem;
        private readonly ToolStripMenuItem _copyLanItem;
        private readonly ToolStripMenuItem _autoStartItem;

        private Process _serverProcess;
        private readonly object _procLock = new object();
        private readonly object _logLock = new object();
        private bool _stoppingIntentionally;
        private bool _externalRunning;

        [DllImport("user32.dll", CharSet = CharSet.Auto)]
        private static extern bool DestroyIcon(IntPtr handle);

        public TrayAppContext()
        {
            _baseDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
            _logPath = Path.Combine(_baseDir, "libretv.log");
            _nextBinPath = Path.Combine(_baseDir, @"node_modules\next\dist\bin\next");

            _iconRunning = CreateBadgeIcon(Color.FromArgb(16, 185, 129), true);
            _iconStopped = CreateBadgeIcon(Color.FromArgb(107, 114, 128), false);

            var menu = new ContextMenuStrip();

            _statusItem = new ToolStripMenuItem("状态：正在启动...") { Enabled = false };
            _startItem = new ToolStripMenuItem("启动服务", null, (s, e) => StartServer(true));
            _stopItem = new ToolStripMenuItem("停止服务", null, (s, e) => StopServer(true));
            _restartItem = new ToolStripMenuItem("重启服务", null, (s, e) => RestartServer());

            _openWebItem = new ToolStripMenuItem("打开网页 (localhost:8080)", null, (s, e) => OpenWeb());
            _copyLanItem = new ToolStripMenuItem("复制投影仪地址", null, (s, e) => CopyLanUrl());
            var openLogItem = new ToolStripMenuItem("查看运行日志", null, (s, e) => OpenLog());
            var openDirItem = new ToolStripMenuItem("打开程序目录", null, (s, e) => Process.Start("explorer.exe", _baseDir));

            _autoStartItem = new ToolStripMenuItem("开机静默自启", null, (s, e) => ToggleAutoStart())
            {
                Checked = IsAutoStartEnabled()
            };

            var exitItem = new ToolStripMenuItem("退出（并停止服务）", null, (s, e) => ExitApp());

            menu.Items.Add(_statusItem);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(_startItem);
            menu.Items.Add(_stopItem);
            menu.Items.Add(_restartItem);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(_openWebItem);
            menu.Items.Add(_copyLanItem);
            menu.Items.Add(openLogItem);
            menu.Items.Add(openDirItem);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(_autoStartItem);
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add(exitItem);

            _trayIcon = new NotifyIcon
            {
                Icon = _iconStopped,
                Text = "LibreTV 后台服务",
                ContextMenuStrip = menu,
                Visible = true
            };

            _trayIcon.MouseClick += (s, e) =>
            {
                if (e.Button == MouseButtons.Left)
                {
                    var mi = typeof(NotifyIcon).GetMethod("ShowContextMenu",
                        System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic);
                    if (mi != null) mi.Invoke(_trayIcon, null);
                }
            };

            UpdateUiState();
            StartServer(true);
        }

        private static Icon CreateBadgeIcon(Color bgColor, bool running)
        {
            using (var bmp = new Bitmap(32, 32))
            using (var g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.Clear(Color.Transparent);

                using (var brush = new SolidBrush(bgColor))
                {
                    g.FillEllipse(brush, 2, 2, 28, 28);
                }

                // White play triangle
                PointF[] triangle =
                {
                    new PointF(12f, 9f),
                    new PointF(12f, 23f),
                    new PointF(23f, 16f)
                };
                using (var white = new SolidBrush(Color.White))
                {
                    g.FillPolygon(white, triangle);
                }

                if (!running)
                {
                    using (var pen = new Pen(Color.FromArgb(220, 38, 38), 3f))
                    {
                        g.DrawLine(pen, 7, 25, 25, 7);
                    }
                }

                IntPtr hIcon = bmp.GetHicon();
                try
                {
                    return (Icon)Icon.FromHandle(hIcon).Clone();
                }
                finally
                {
                    DestroyIcon(hIcon);
                }
            }
        }

        private bool IsServerRunning()
        {
            lock (_procLock)
            {
                return _serverProcess != null && !_serverProcess.HasExited;
            }
        }

        private static bool IsPortInUse(int port)
        {
            try
            {
                var props = IPGlobalProperties.GetIPGlobalProperties();
                foreach (var ep in props.GetActiveTcpListeners())
                {
                    if (ep.Port == port) return true;
                }
            }
            catch { }
            return false;
        }

        private static string GetLanIp()
        {
            string fallback = null;
            try
            {
                foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.OperationalStatus != OperationalStatus.Up) continue;
                    if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                    string desc = (ni.Description + " " + ni.Name).ToLowerInvariant();
                    if (desc.Contains("virtual") || desc.Contains("vmware") || desc.Contains("vbox") ||
                        desc.Contains("clash") || desc.Contains("mihomo") || desc.Contains("tailscale") ||
                        desc.Contains("wintun") || desc.Contains("hyper-v"))
                    {
                        continue;
                    }

                    foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                    {
                        if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                        string ip = ua.Address.ToString();
                        if (ip.StartsWith("198.18.") || ip.StartsWith("198.19.") ||
                            ip.StartsWith("169.254.") || ip.StartsWith("127.") ||
                            ip.StartsWith("192.168.56."))
                        {
                            continue;
                        }
                        if (ip.StartsWith("192.168.")) return ip;
                        if (fallback == null && (ip.StartsWith("10.") || ip.StartsWith("172."))) fallback = ip;
                    }
                }
            }
            catch { }
            return fallback ?? "127.0.0.1";
        }

        private static string FindNodeExe()
        {
            string defaultPath = @"C:\Program Files\nodejs\node.exe";
            if (File.Exists(defaultPath)) return defaultPath;
            string x86Path = @"C:\Program Files (x86)\nodejs\node.exe";
            if (File.Exists(x86Path)) return x86Path;
            return "node.exe";
        }

        private void AppendLog(string line)
        {
            if (line == null) return;
            lock (_logLock)
            {
                try
                {
                    File.AppendAllText(_logPath,
                        string.Format("[{0:HH:mm:ss}] {1}{2}", DateTime.Now, line, Environment.NewLine),
                        Encoding.UTF8);
                }
                catch { }
            }
        }

        private void StartServer(bool showBalloon)
        {
            if (IsServerRunning())
            {
                UpdateUiState();
                return;
            }

            if (!File.Exists(_nextBinPath))
            {
                MessageBox.Show(
                    "未找到 Next.js 运行文件：\n" + _nextBinPath + "\n\n请将 LibreTV-Launcher.exe 放在 LibreTV 项目根目录中运行。",
                    "LibreTV 启动失败",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
                return;
            }

            if (IsPortInUse(Port))
            {
                _externalRunning = true;
                UpdateUiState();
                if (showBalloon)
                {
                    _trayIcon.ShowBalloonTip(3500, "LibreTV 端口 8080 已在运行",
                        "检测到 8080 端口已被占用（可能是之前的 cmd 窗口未关闭）。请关闭旧窗口后点击“重启服务”。",
                        ToolTipIcon.Warning);
                }
                return;
            }

            _externalRunning = false;
            _stoppingIntentionally = false;

            try
            {
                File.WriteAllText(_logPath,
                    string.Format("=== LibreTV 启动于 {0:yyyy-MM-dd HH:mm:ss} ==={1}", DateTime.Now, Environment.NewLine),
                    Encoding.UTF8);
            }
            catch { }

            var psi = new ProcessStartInfo
            {
                FileName = FindNodeExe(),
                Arguments = string.Format("\"{0}\" start -H 0.0.0.0 -p {1}", _nextBinPath, Port),
                WorkingDirectory = _baseDir,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8
            };

            try
            {
                var proc = new Process { StartInfo = psi, EnableRaisingEvents = true };
                proc.OutputDataReceived += (s, e) => AppendLog(e.Data);
                proc.ErrorDataReceived += (s, e) => AppendLog("[ERR] " + e.Data);
                proc.Exited += (s, e) =>
                {
                    bool unexpected = !_stoppingIntentionally;
                    lock (_procLock)
                    {
                        if (_serverProcess == proc) _serverProcess = null;
                    }
                    try
                    {
                        _trayIcon.ContextMenuStrip.BeginInvoke((Action)(() =>
                        {
                            UpdateUiState();
                            if (unexpected)
                            {
                                _trayIcon.ShowBalloonTip(4000, "LibreTV 服务意外退出",
                                    "请右键托盘图标点击“查看运行日志”排查原因。",
                                    ToolTipIcon.Error);
                            }
                        }));
                    }
                    catch { }
                };

                proc.Start();
                proc.BeginOutputReadLine();
                proc.BeginErrorReadLine();

                lock (_procLock)
                {
                    _serverProcess = proc;
                }

                UpdateUiState();

                if (showBalloon)
                {
                    string lanIp = GetLanIp();
                    _trayIcon.ShowBalloonTip(3500, "LibreTV 已在后台启动",
                        string.Format("本机：http://localhost:{0}\n投影仪：http://{1}:{0}", Port, lanIp),
                        ToolTipIcon.Info);
                }
            }
            catch (Exception ex)
            {
                AppendLog("启动异常: " + ex.Message);
                MessageBox.Show("启动 LibreTV 失败：\n" + ex.Message, "错误", MessageBoxButtons.OK, MessageBoxIcon.Error);
                UpdateUiState();
            }
        }

        private void StopServer(bool showBalloon)
        {
            _stoppingIntentionally = true;
            _externalRunning = false;
            Process proc;
            lock (_procLock)
            {
                proc = _serverProcess;
                _serverProcess = null;
            }

            if (proc != null)
            {
                try
                {
                    if (!proc.HasExited)
                    {
                        var killPsi = new ProcessStartInfo
                        {
                            FileName = "taskkill.exe",
                            Arguments = string.Format("/PID {0} /T /F", proc.Id),
                            UseShellExecute = false,
                            CreateNoWindow = true
                        };
                        using (var k = Process.Start(killPsi))
                        {
                            if (k != null) k.WaitForExit(3000);
                        }
                    }
                }
                catch { }
                finally
                {
                    try { proc.Dispose(); } catch { }
                }
                AppendLog("服务已由用户手动停止。");
            }

            UpdateUiState();
            if (showBalloon)
            {
                _trayIcon.ShowBalloonTip(2500, "LibreTV 已停止", "后台服务已关闭，可随时点击托盘图标重新启动。", ToolTipIcon.Info);
            }
        }

        private void RestartServer()
        {
            StopServer(false);
            Thread.Sleep(500);
            StartServer(true);
        }

        private void UpdateUiState()
        {
            bool running = IsServerRunning();
            string lanIp = GetLanIp();
            string lanUrl = string.Format("http://{0}:{1}", lanIp, Port);

            if (running)
            {
                _trayIcon.Icon = _iconRunning;
                _trayIcon.Text = "LibreTV 运行中 (" + lanUrl + ")";
                _statusItem.Text = "状态：运行中 (端口 " + Port + ")";
                _startItem.Enabled = false;
                _stopItem.Enabled = true;
                _restartItem.Enabled = true;
                _openWebItem.Enabled = true;
            }
            else if (_externalRunning)
            {
                _trayIcon.Icon = _iconRunning;
                _trayIcon.Text = "LibreTV 端口 8080 被外部进程占用";
                _statusItem.Text = "状态：端口 8080 已被外部占用";
                _startItem.Enabled = true;
                _stopItem.Enabled = false;
                _restartItem.Enabled = true;
                _openWebItem.Enabled = true;
            }
            else
            {
                _trayIcon.Icon = _iconStopped;
                _trayIcon.Text = "LibreTV 已停止";
                _statusItem.Text = "状态：已停止";
                _startItem.Enabled = true;
                _stopItem.Enabled = false;
                _restartItem.Enabled = false;
                _openWebItem.Enabled = false;
            }

            _copyLanItem.Text = "复制投影仪地址 (" + lanUrl + ")";
        }

        private void OpenWeb()
        {
            try
            {
                Process.Start(new ProcessStartInfo("http://localhost:" + Port) { UseShellExecute = true });
            }
            catch { }
        }

        private void CopyLanUrl()
        {
            string url = string.Format("http://{0}:{1}", GetLanIp(), Port);
            try
            {
                Clipboard.SetText(url);
                _trayIcon.ShowBalloonTip(2000, "已复制投影仪地址", url, ToolTipIcon.Info);
            }
            catch { }
        }

        private void OpenLog()
        {
            try
            {
                if (!File.Exists(_logPath)) File.WriteAllText(_logPath, "", Encoding.UTF8);
                Process.Start(new ProcessStartInfo(_logPath) { UseShellExecute = true });
            }
            catch { }
        }

        private bool IsAutoStartEnabled()
        {
            try
            {
                using (var key = Registry.CurrentUser.OpenSubKey(RunRegPath, false))
                {
                    if (key == null) return false;
                    object val = key.GetValue(RunRegName);
                    return val != null && val.ToString().IndexOf(Application.ExecutablePath, StringComparison.OrdinalIgnoreCase) >= 0;
                }
            }
            catch
            {
                return false;
            }
        }

        private void ToggleAutoStart()
        {
            try
            {
                using (var key = Registry.CurrentUser.OpenSubKey(RunRegPath, true))
                {
                    if (key == null) return;
                    if (_autoStartItem.Checked)
                    {
                        key.DeleteValue(RunRegName, false);
                        _autoStartItem.Checked = false;
                        _trayIcon.ShowBalloonTip(2000, "已取消开机自启", "下次开机不会自动启动 LibreTV。", ToolTipIcon.Info);
                    }
                    else
                    {
                        key.SetValue(RunRegName, "\"" + Application.ExecutablePath + "\"");
                        _autoStartItem.Checked = true;
                        _trayIcon.ShowBalloonTip(2000, "已开启开机静默自启", "下次开机将自动在后台启动 LibreTV。", ToolTipIcon.Info);
                    }
                }
            }
            catch (Exception ex)
            {
                MessageBox.Show("设置开机自启失败：" + ex.Message, "错误", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }

        private void ExitApp()
        {
            StopServer(false);
            _trayIcon.Visible = false;
            _trayIcon.Dispose();
            _iconRunning.Dispose();
            _iconStopped.Dispose();
            ExitThread();
        }
    }
}
