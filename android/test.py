"""Проверка настоящего приложения на эмуляторе: поиск, матч в роли создателя и гостя, обрыв, «Назад».
Второй телефон изображает этот скрипт. Нужен debug-APK, уже установленный."""
import base64, json, queue, re, socket, subprocess, sys, threading, time
import websocket

PKG = 'uz.bit.chess'
TOK = 'aabbccddeeff0011'


def adb(*a, raw=False):
    r = subprocess.run(['adb', *a], capture_output=True, timeout=60)
    return r.stdout if raw else r.stdout.decode(errors='replace').strip()


def until(f, what, t=25):
    end = time.time() + t
    while time.time() < end:
        try:
            v = f()
            if v:
                return v
        except (OSError, KeyError, TypeError, IndexError):
            pass
        time.sleep(.3)
    raise AssertionError('не дождались: ' + what)


class App:
    def __init__(self):
        pid = until(lambda: adb('shell', 'pidof', PKG), 'процесс')
        adb('forward', 'tcp:9222', f'localabstract:webview_devtools_remote_{pid}')
        import urllib.request
        page = until(lambda: json.load(urllib.request.urlopen('http://127.0.0.1:9222/json', timeout=5))[0], 'страница')
        self.ws = websocket.create_connection(page['webSocketDebuggerUrl'], suppress_origin=True, timeout=30)
        self.n = 0

    def js(self, code):
        self.n += 1
        self.ws.send(json.dumps({'id': self.n, 'method': 'Runtime.evaluate', 'params': {'expression': code, 'returnByValue': True, 'awaitPromise': True}}))
        while True:
            m = json.loads(self.ws.recv())
            if m.get('id') == self.n:
                r = m['result']
                assert 'exceptionDetails' not in r, r
                return r['result'].get('value')

    def move(self, s):
        assert self.js('''(()=>{const C=__chess,A=C.AR();let P=C.parse(C.START);for(const x of A.st.sans)P=C.make(P,C.legal(P).find(m=>C.san(P,m)===x));
          const m=C.legal(P).find(m=>C.san(P,m)===%s),q=i=>document.querySelector('#b5 [data-s="'+i+'"]').click();q(m.f);q(m.t);return true})()''' % json.dumps(s))

    def text(self):
        return self.js("document.getElementById('s5').innerText")


class Peer:
    def __init__(self, s):
        self.s, self.q = s, queue.Queue()
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        try:
            for line in self.s.makefile(encoding='utf-8'):
                self.q.put(json.loads(line))
        except (OSError, ValueError):
            pass
        self.q.put(None)

    def send(self, **m):
        self.s.sendall((json.dumps(m) + '\n').encode())

    def wait(self, ok, what, t=20):
        end = time.time() + t
        while True:
            m = self.q.get(timeout=max(.1, end - time.time()))
            assert m, 'связь закрыта: ' + what
            if ok(m):
                return m


def shot(name):
    open(f'out/{name}.png', 'wb').write(adb('exec-out', 'screencap', '-p', raw=True))


def step(t):
    print('✓', t, flush=True)


adb('logcat', '-c')
adb('shell', 'settings', 'put', 'secure', 'immersive_mode_confirmations', 'confirmed')  # окошко Android «во весь экран»
adb('shell', 'cmd', 'uimode', 'night', 'no')
adb('shell', 'am', 'start', '-W', '-n', f'{PKG}/.MainActivity')
a = App()
until(lambda: a.js('!!(window.__chess&&BitNative&&document.fonts)'), 'программа загрузилась')
print('WebView:', a.js('navigator.userAgent'), '| версия', a.js('BitNative.ver()'), '| адреса', a.js('BitNative.ips()'))
assert a.js("document.fonts.load('16px Rubik','Привет').then(f=>f.length)") > 0, 'шрифт'
step('запуск, шрифт внутри приложения')
dark = "matchMedia('(prefers-color-scheme:dark)').matches"
assert a.js(dark) is False, 'светлая тема'
adb('shell', 'cmd', 'uimode', 'night', 'yes'); until(lambda: a.js(dark), 'тёмная тема')
adb('shell', 'cmd', 'uimode', 'night', 'no'); until(lambda: not a.js(dark), 'снова светлая')
step('тема как на телефоне')
time.sleep(1); shot('1-home')
a.js("location.hash='net';document.getElementById('aN').value='Али';document.getElementById('aC').value='w';document.getElementById('aM').value='5';1")
time.sleep(1); shot('2-arena')

# приложение создаёт игру
a.js("document.getElementById('aGo').click();1")
adb('forward', 'tcp:47816', 'tcp:47816')
port = re.search(r'emulator-(\d+)', adb('devices')).group(1)
tok = open(__import__('os').path.expanduser('~/.emulator_console_auth_token')).read().strip()
with socket.create_connection(('127.0.0.1', int(port)), 5) as c:
    c.sendall(f'auth {tok}\nredir add udp:47815:47815\nquit\n'.encode())
    print('консоль:', b''.join(iter(lambda: c.recv(999), b'')).decode()[-60:].strip().replace('\n', ' '))


def ask():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as u:
        u.settimeout(1)
        u.sendto(b'BIT?1', ('127.0.0.1', 47815))
        return u.recv(2000).decode()


ans = until(ask, 'ответ на поиск')
room = json.loads(ans[5:])
assert ans.startswith('BIT!1') and room['n'] == 'Али' and room['tm'] == 5, ans
step('другой телефон находит игру: ' + ans)


def join():
    p = Peer(socket.create_connection(('127.0.0.1', 47816), 5))
    p.send(k='hi', v=1, n='Вера', a='q', tok=TOK)
    return p, p.wait(lambda m: m['k'] == 'sync', 'вход')['st']


p, st = join()
assert st['names'] == ['Али', 'Вера'] and st['hc'] == 'w', st
step('друг вошёл в игру')
a.move('e4'); p.wait(lambda m: m['k'] == 'sync' and m['st']['sans'] == ['e4'], 'ход e4')
p.send(k='mv', i=1, s='e5'); until(lambda: 'Твой ход' in a.text(), 'ход друга')
p.send(k='ph', i=1); until(lambda: 'Хороший ход' in a.text(), 'фраза')
time.sleep(.5); shot('3-game')
step('ходы и фразы идут в обе стороны')
p.s.shutdown(socket.SHUT_RDWR); p.s.close()
until(lambda: 'Связь пропала' in a.text(), 'обрыв')
p, st = join()
assert st['sans'] == ['e4', 'e5']
until(lambda: 'Твой ход' in a.text(), 'возврат')
step('после обрыва партия продолжилась')
adb('shell', 'input', 'keyevent', 'HOME'); time.sleep(4)
p.send(k='ping')
adb('shell', 'am', 'start', '-n', f'{PKG}/.MainActivity'); time.sleep(1)
a.move('Nf3'); p.wait(lambda m: m['k'] == 'sync' and len(m['st']['sans']) == 3, 'ход после сворачивания')
step('приложение свернули и открыли, матч идёт')
adb('shell', 'input', 'keyevent', 'BACK'); until(lambda: a.js('location.hash') == '#home', 'Назад')
a.js("location.hash='net';1")
step('кнопка «Назад» ведёт в меню')
p.send(k='res'); st = p.wait(lambda m: m['k'] == 'sync' and m['st']['over'], 'сдача')['st']
assert st['over'] == {'w': 'w', 'why': 'res'} and st['score'] == [1, 0], st
until(lambda: 'Победа' in a.text(), 'победа')
a.js("(b=>{b.click();b.click()})(document.getElementById('aEx'));1")
p.wait(lambda m: m['k'] == 'bye', 'прощание')
time.sleep(1.5)
try:
    until(ask, '', 3); raise SystemExit('игра видна после выхода')
except AssertionError:
    pass
step('после выхода игра пропала из поиска')

# приложение входит в чужую игру: из эмулятора этот компьютер виден как 10.0.2.2
adb('forward', '--remove', 'tcp:47816')
srv = socket.create_server(('0.0.0.0', 47816))
srv.settimeout(20)
a.js("document.getElementById('aX').value='10.0.2.2';document.getElementById('aIn').click();1")
g = Peer(srv.accept()[0])
hi = g.wait(lambda m: m['k'] == 'hi', 'приветствие')
assert hi['n'] == 'Али' and hi['v'] == 1, hi
S = {'id': '00112233445566aa', 'hc': 'w', 'tm': 0, 'to': 1, 'no': 1, 'names': ['Вера', 'Али'], 'av': ['q', 'N'], 'clk': [0, 0], 'score': [0, 0], 'ready': [0, 0], 'draw': -1, 'sans': ['e4'], 'over': None, 'done': False}
g.send(k='sync', st=S)
until(lambda: 'Соперник сыграл e4' in a.text(), 'доска гостя')
a.move('c5')
assert g.wait(lambda m: m['k'] == 'mv', 'ход гостя') == {'k': 'mv', 'i': 1, 's': 'c5'}
g.s.shutdown(socket.SHUT_RDWR); g.s.close()
g = Peer(srv.accept()[0])
assert g.wait(lambda m: m['k'] == 'hi', 'возврат гостя')['tok'] == hi['tok']
step('вход в чужую игру и сам восстановил связь')
shot('4-guest')

# звёзды переживают перезапуск
a.js("localStorage.setItem('bit-chess-1',JSON.stringify({p0:3}));1"); time.sleep(6)
adb('shell', 'am', 'force-stop', PKG); adb('shell', 'am', 'start', '-W', '-n', f'{PKG}/.MainActivity')
a = App(); until(lambda: a.js("window.__chess&&document.getElementById('tot').textContent") == '★ 3', 'звёзды')
step('звёзды сохранились после перезапуска')
log = adb('logcat', '-d')
assert 'FATAL EXCEPTION' not in log, log[log.index('FATAL'):][:2500]
print('ВСЁ ПРОШЛО')
