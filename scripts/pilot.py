# 自动驾驶：像真人一样转动模拟手机，跟着 App 的圆点走。用模拟器的 gRPC 接口控制手机姿态。
import math, os, re, subprocess, sys, threading, time, glob
SDK = os.environ.get('ANDROID_HOME', '')
proto = next(iter(glob.glob(SDK + '/emulator/lib/emulator_controller.proto')), None)
os.makedirs('/tmp/pb', exist_ok=True)
subprocess.run([sys.executable, '-m', 'grpc_tools.protoc', '-I' + os.path.dirname(proto), '--python_out=/tmp/pb', '--grpc_python_out=/tmp/pb', proto], check=True)
sys.path.insert(0, '/tmp/pb')
import grpc, emulator_controller_pb2 as pb, emulator_controller_pb2_grpc as rpc
em = rpc.EmulatorControllerStub(grpc.insecure_channel('localhost:8554'))
ROT = pb.PhysicalModelValue.PhysicalType.Value('ROTATION')
POS = pb.PhysicalModelValue.PhysicalType.Value('POSITION')
pose, euler = [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]
def hold(p):
    """p = 抬头、往左转、歪，都是拿手机的人的说法。模拟器要的是绕世界坐标轴依次转的角度，换算一下。"""
    pose[:] = p
    a, b, c = map(math.radians, p); ca, sa, cb, sb, cc, sc = math.cos(a), math.sin(a), math.cos(b), math.sin(b), math.cos(c), math.sin(c)
    r = [[cb * cc + sb * sa * sc, -cb * sc + sb * sa * cc, sb * ca], [ca * sc, ca * cc, -sa], [-sb * cc + cb * sa * sc, sb * sc + cb * sa * cc, cb * ca]]
    e = [math.degrees(v) for v in (math.atan2(-r[1][2], r[2][2]), math.asin(max(-1, min(1, r[0][2]))), math.atan2(-r[0][1], r[0][0]))]
    # 同一个姿态有两种写法，选离上一次近的那种，免得模拟器绕一大圈转过去
    e = min(([v + 360 * round((w - v) / 360) for v, w in zip(k, euler)] for k in (e, [e[0] + 180, 180 - e[1], e[2] + 180])), key=lambda k: sum(abs(v - w) for v, w in zip(k, euler)))
    euler[:] = e
    em.setPhysicalModel(pb.PhysicalModelValue(target=ROT, value=pb.ParameterValue(data=e)))
def glide(to, sec=1.0):
    a = list(pose); n = max(1, int(sec * 30))
    for i in range(1, n + 1):
        k = i / n; k = k * k * (3 - 2 * k); hold([x + (y - x) * k for x, y in zip(a, to)]); time.sleep(1 / 30)
def shot(name, clean=True):
    if clean: screen()
    d = subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout; open('/tmp/s.png', 'wb').write(d)
    from PIL import Image; Image.open('/tmp/s.png').convert('RGB').resize((540, 1200)).save(f'/tmp/shots/{name}.jpg', quality=85)
sh = lambda *a: subprocess.run(['adb', 'shell', *a], capture_output=True, text=True).stdout
last = {}
def listen():
    p = subprocess.Popen(['adb', 'logcat', '-v', 'raw', '-T', '1', '-s', 'Huipai:D'], stdout=subprocess.PIPE, text=True, errors='replace')
    for l in p.stdout:
        m = re.search(r'phase=(\S+) dot=(\S+?),(\S+)', l)
        if m: last.update(phase=m[1], lean=float(re.search(r'lean=(\S+)', l)[1]) if 'lean=' in l else 0, x=None if m[2] == 'null' else float(m[2]), y=None if m[3] == 'null' else float(m[3]), raw=l.strip(), at=time.time(), n=last.get('n', 0) + 1)
threading.Thread(target=listen, daemon=True).start()
def screen():
    """读屏幕上的字。模拟手机太慢时系统会弹“某某 isn't responding”挡住屏幕，和我们无关，关掉再读。"""
    for _ in range(4):
        sh('uiautomator', 'dump', '/data/local/tmp/ui.xml'); x = sh('cat', '/data/local/tmp/ui.xml')
        m = re.search(r'text="(?:Close app|Wait)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        if 'responding' not in x or not m: return x
        a, b, c, d = map(int, m.groups()); sh('input', 'tap', str((a + c) // 2), str((b + d) // 2)); time.sleep(1.5)
    return x
def find(t):
    x = screen()
    for m in re.finditer(r'<node [^>]*>', x):
        if f'text="{t}"' in m[0] or f'content-desc="{t}"' in m[0]:
            a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', m[0]).groups()); return (a + c) // 2, (b + d) // 2
    print('没找到', t, re.findall(r'text="([^"]+)"', x)[:20])
def tap_text(t):
    at = find(t)
    if at: sh('input', 'tap', *map(str, at))
    return bool(at)
def drive(limit, seen):
    """跟着圆点走，直到可以拍。模拟手机很慢（一秒两三帧），所以每来一帧新的才动一步。返回用了几秒；没走成返回 None。"""
    t0 = time.time(); trace = []; n = last.get('n', 0)
    while last.get('phase') == 'READY' and time.time() - t0 < 4: time.sleep(.1)      # 刚转过来，等它发现换了场景
    while time.time() - t0 < limit:
        if last.get('n', 0) == n: time.sleep(.02); continue
        s = dict(last); n = s['n']; ph = s['phase']
        if not trace or trace[-1][1] != ph: trace.append((round(time.time() - t0, 1), ph, s['raw'][-90:]))
        if ph == 'GUIDE' and seen and not os.path.exists(f'/tmp/shots/{seen}.jpg'): shot(seen)
        if ph in ('GUIDE', 'HELP_FAR', 'HELP_NEAR') and s.get('x') is not None:
            dx, dy = max(-.7, min(.7, s['x'] - .5)), max(-.7, min(.7, s['y'] - .5))
            # 圆点在右边 → 手机往右转（偏航角变小）；圆点在上面 → 手机往上抬
            hold([pose[0] - dy * 22, pose[1] - dx * 16, pose[2]])
        if '转正' in s['raw']: hold([pose[0], pose[1], pose[2] + s['lean'] * .6])
        if ph in ('READY', 'HELP_READY'):
            print('   走法 ', '  '.join(f'{a}s {b}' for a, b, _ in trace)); return time.time() - t0
    print('   没走成', trace[-6:]); return None
def using(where, *want):
    """问系统：我们正在用相机、麦克风吗。麦克风只许在开着实况、停在取景界面时用，这是答应过用户的，不对就不发版。"""
    got = [k for k in ('CAMERA', 'RECORD_AUDIO') if '(running)' in sh('cmd', 'appops', 'get', 'app.huipai', k)]
    print(where, '：在用', got, '' if got == list(want) else '!! 麦克风不该开着' if 'RECORD_AUDIO' in got and 'RECORD_AUDIO' not in want else '（和想的不一样）')
def wait_text(t, sec):
    for _ in range(int(sec / 1.5)):
        if t in screen(): return True
        time.sleep(1)
    print('没等到', t); return False
if sys.argv[1] == 'clear':
    screen()
elif sys.argv[1] == 'fix':      # 诊断页上点「一键改好」
    t0 = time.time(); tap_text('一键改好'); ok = wait_text('存到相册', 60); print('   改好了' if ok else '   没改成', round(time.time() - t0, 1), '秒', re.findall(r'text="([^"]+)"', screen())); shot(sys.argv[2] + '-fixed')
    if ok and 'passerby' in sys.argv[2]: tap_text('存到相册'); wait_text('已存到相册，原图没动', 20)
    for _ in range(2): sh('input', 'keyevent', 'KEYCODE_BACK'); time.sleep(1)
elif sys.argv[1] == 'live':
    hold([-5, 0, 0]); time.sleep(1)
    print(sh('am', 'start', '-W', '-n', 'app.huipai/.MainActivity')); time.sleep(4); shot('02-mic'); print('问麦克风', tap_text('While using the app')); time.sleep(6); print('第一条', last.get('raw'), '条数', last.get('n'))
    using('取景，开着实况', 'CAMERA', 'RECORD_AUDIO')
    n0, t0 = last.get('n', 0), time.time(); time.sleep(3); print('每秒帧数', round((last.get('n', 0) - n0) / (time.time() - t0), 1))
    # 实况：一边转一边拍，视频里应该看得到画面在动。拍完先关掉：模拟手机没有录像的芯片，全靠算，后面会很慢
    b = find('拍照'); glide([-5, 6, 0], .5); threading.Thread(target=lambda: (time.sleep(1.5), sh('input', 'tap', *map(str, b)))).start(); glide([-5, 24, 0], 4); time.sleep(12); shot('1a-live')
    glide([-5, 0, 90], .8); time.sleep(2); tap_text('拍照'); time.sleep(12); print('关实况', tap_text('实况')); glide([-5, 0, 0], .8); time.sleep(2); using('取景，关了实况', 'CAMERA')
    for i, (p, y) in enumerate([(-5, 0), (-12, 38), (2, 70), (-5, -40)]):
        glide([p, y, 0], 1.0); time.sleep(.4); r = drive(45, f'2{i}-a-guide'); time.sleep(.6); shot(f'2{i}-b-{"ready" if r else "stuck"}'); print(f'朝向 {y}：', r and round(r, 1), '|', last.get('raw'))
    glide([-5, 0, 12], .8); time.sleep(1); shot('2a-tilted'); print('歪着拿：', last.get('raw')); glide([-5, 0, 0], .5)
    glide([-5, 0, 90], .8); r = drive(25, ''); shot('2b-landscape'); print('横着拿：', last.get('raw')); glide([-5, 0, 0], .8); time.sleep(2)
    print('开实况', tap_text('实况')); drive(40, ''); print('按快门', tap_text('拍照')); [(time.sleep(.7), shot(f'2c-justshot{k}', False)) for k in range(7)]; time.sleep(4); tap_text('刚拍的'); time.sleep(1.5); shot('2d-review')
    using('看照片')
    at = find('实况，按住看')      # 按住照片，看它动不动
    if at:
        p = subprocess.Popen(['adb', 'shell', 'input', 'swipe', *map(str, [at[0], at[1] - 200, at[0], at[1] - 200]), '5000'])
        for k in range(3): time.sleep(1); shot(f'2d-film{k}', False)
        p.wait()
    sh('input', 'keyevent', 'KEYCODE_BACK')
    time.sleep(1); tap_text('更多'); time.sleep(1); shot('2e-more'); using('更多'); sh('input', 'keyevent', 'KEYCODE_BACK'); time.sleep(1); print('再关实况', tap_text('实况')); time.sleep(2)
    # 点一下要拍的东西：点在画面左下（0.3, 0.7），主角就得在那里
    sh('input', 'tap', '324', '1290'); time.sleep(.8); shot('2f-picked'); print('点了以后', last.get('raw')); r = drive(30, '2g-guide'); time.sleep(.5); shot('2h-ready'); print('照点的拍：', r, last.get('raw'))
    # 拍过一张以后转到旁边：不该再往回带
    tap_text('拍照'); time.sleep(5); glide([-5, 24, 0], .8); r = drive(30, ''); print('拍完转开：', r, last.get('raw')); shot('2i-turned')
    # 另一间屋的墙上挂着一张人像：站得远（该让人走近）、站得近（该好好带人像）
    for d in (3.6, 1.7):
        em.setPhysicalModel(pb.PhysicalModelValue(target=POS, value=pb.ParameterValue(data=[-.807 - .5 * d, 0, 5.316 - .866 * d]))); glide([4, 210, 0], .5); time.sleep(5)
        shot(f'5{d}-a', False); print('人像', d, '米', last.get('raw')); r = drive(25, f'5{d}-b-guide'); shot(f'5{d}-c'); print('   ', r, last.get('raw'))
    em.setPhysicalModel(pb.PhysicalModelValue(target=POS, value=pb.ParameterValue(data=[0, 0, 0])))
else:
    hold([-5, 20, 0]); time.sleep(1.5); tap_text('请人帮拍'); time.sleep(1.5); shot('41-set'); tap_text('定好了，交给对方'); time.sleep(1.5); shot('42-same')
    glide([-5, 80, 0], .8); time.sleep(.5); shot('43-far'); print('转开以后', last.get('raw')); r = drive(40, ''); time.sleep(.3); shot('44-back'); print('找回来用了', r, last.get('raw'))
    tap_text('拍照'); time.sleep(5); shot('45-taken'); sh('input', 'keyevent', 'KEYCODE_BACK')
