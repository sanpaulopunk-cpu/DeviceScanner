"""PRIME GUI for the loopback-only PNR server. Windows x64."""
import os
import secrets
import socket
import sqlite3
import sys
import threading
import tkinter as tk
from pathlib import Path
from tkinter import messagebox
import webbrowser
import desktop
import pnr


class LocalServer(desktop.ThreadingHTTPServer):
    allow_reuse_address = os.name != 'nt'

    def server_bind(self):
        if os.name == 'nt':
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()


class Service:
    def __init__(self, path, port):
        self.server = LocalServer(('127.0.0.1', port), desktop.Reader)
        self.thread = None
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            self.store = pnr.PNR(path)
            self.server.address = '127.0.0.1:' + str(self.server.server_port)
            self.store.origin = 'http://' + self.server.address
            self.server.store = self.store
            with self.store.connection() as db:
                self.first = db.execute("SELECT 1 FROM users WHERE role='admin'").fetchone() is None
        except Exception:
            self.server.server_close()
            raise

    def setup(self, password, repeat):
        if not self.first:
            raise ValueError('Учётная запись уже создана.')
        if not 12 <= len(password) <= 256:
            raise ValueError('Введите от 12 до 256 символов.')
        if password != repeat:
            raise ValueError('Пароли не совпадают. Повторите ввод.')
        with self.store.connection() as db:
            self.store.create(db, 'admin', password, 'admin')
        self.first = False

    def start(self):
        if self.first or self.thread:
            raise RuntimeError('Invalid service state')
        self.thread = threading.Thread(target=self.server.serve_forever,
                                       kwargs={'poll_interval': .15}, daemon=True)
        self.thread.start()

    def close(self):
        if self.thread and self.thread.is_alive():
            self.server.shutdown()
            self.thread.join()
        self.server.server_close()


INK, MUTED, BLUE, PAPER = '#102547', '#506580', '#1B56D7', '#F3F6FB'
FONT = 'Segoe UI'


class Window:
    def __init__(self, root, service, testing=False):
        self.root, self.service, self.testing = root, service, testing
        self.url = service.store.origin
        root.title('PRIME  ·  Сервер ПНР')
        root.configure(bg=PAPER)
        root.resizable(False, False)
        root.protocol('WM_DELETE_WINDOW', self.exit)
        top = tk.Frame(root, bg=INK, padx=26, pady=17)
        top.pack(fill='x')
        tk.Label(top, text='PRIME', fg='#C1DA53', bg=INK,
                 font=(FONT, 17, 'bold')).pack(side='left')
        tk.Label(top, text='Сервер ПНР', fg='white', bg=INK,
                 font=(FONT, 11)).pack(side='right')
        self.body = tk.Frame(root, bg=PAPER, padx=26, pady=21)
        self.body.pack(fill='both', expand=True)
        if service.first:
            self.setup()
        else:
            self.running()

    def label(self, text, size=10, color=INK, strong=False, pad=5):
        row = tk.Label(self.body, text=text, anchor='w', justify='left', bg=PAPER,
                       fg=color, font=(FONT, size, 'bold' if strong else 'normal'))
        row.pack(fill='x', pady=(0, pad))
        return row

    def button(self, text, command, primary=False):
        btn = tk.Button(self.body, text=text, font=(FONT, 11, 'bold'),
                        command=command, bg=BLUE if primary else '#E1E9F7',
                        fg='white' if primary else INK, padx=15, pady=9,
                        activebackground='#1744A6', activeforeground='white',
                        relief='flat', cursor='hand2', borderwidth=0)
        btn.pack(fill='x', pady=(4, 5))
        return btn

    def setup(self):
        self.label('Создайте пароль', 16, INK, True, 6)
        self.label('Логин администратора — admin.\nПароль должен содержать от 12 до 256 символов.', 10, MUTED, pad=16)
        self.fields = []
        for prompt in ('Пароль', 'Повторите пароль'):
            self.label(prompt, strong=True)
            box = tk.Frame(self.body, bg='#B6C7E0', padx=1, pady=1)
            box.pack(fill='x', pady=(0, 10))
            entry = tk.Entry(box, show='•', font=(FONT, 12), width=38,
                             fg=INK, relief='flat', borderwidth=6)
            entry.pack(fill='x')
            self.fields.append(entry)
        self.fields[0].bind('<Return>', lambda e: self.fields[1].focus_set())
        self.fields[1].bind('<Return>', lambda e: self.submit())
        self.fields[0].focus_set()
        self.error = self.label('', 10, '#B42335')
        self.submit_button = self.button('Запустить сервер', self.submit, True)

    def submit(self):
        try:
            self.service.setup(*(e.get() for e in self.fields))
        except (ValueError, pnr.Failure) as err:
            self.error.configure(text=err.text if isinstance(err, pnr.Failure) else str(err))
            self.fields[1].delete(0, 'end')
            return
        except (OSError, sqlite3.Error):
            self.error.configure(text='Ошибка записи. Проверьте доступ к папке базы.')
            return
        for e in self.fields:
            e.delete(0, 'end')
        self.running()

    def running(self):
        self.service.start()
        for widget in self.body.winfo_children():
            widget.destroy()
        self.label('●  Сервер работает', 15, '#08755B', True, 8)
        self.label('Доступ с этого компьютера  ·  Логин admin', 10, INK)
        self.label(self.url + '/admin', 10, MUTED, pad=17)
        self.button('Панель администратора', lambda: self.open('/admin'), True)
        self.button('Рабочие таблицы', lambda: self.open('/'))
        self.label('Окно можно свернуть. При его закрытии\nсервер остановится, данные сохранятся.', 10, MUTED, pad=10)
        self.button('Остановить и выйти', self.exit)
        if not self.testing:
            self.root.after(350, lambda: self.open('/admin'))

    def open(self, page):
        try:
            if not webbrowser.open(self.url + page):
                raise OSError()
        except (OSError, webbrowser.Error):
            messagebox.showinfo('PRIME', 'Откройте в браузере адрес\n' + self.url + page, parent=self.root)

    def exit(self):
        if self.service.thread and not messagebox.askyesno(
                'PRIME', 'Остановить сервер и закрыть окно?\nДанные останутся на компьютере.', parent=self.root):
            return
        self.root.destroy()


def run():
    if os.name == 'nt':
        import ctypes
        ctypes.windll.user32.SetProcessDPIAware()
    root = tk.Tk()
    root.withdraw()
    path = Path(os.environ.get('LOCALAPPDATA', str(Path.home()))) / 'DeviceScanner-PNR' / 'pnr.sqlite3'
    try:
        service = Service(path, desktop.PORT)
    except OSError as err:
        if getattr(err, 'winerror', None) in (10048, 10013) or err.errno == 98:
            text = ('Порт 18743 уже занят или недоступен.\nЕсли запущен Start-Admin.cmd или Start-Windows.cmd, '
                    'закройте его окно.\nЕсли PRIME уже работает, вернитесь к его окну.')
        else:
            text = 'Не удалось запустить сервер. Проверьте доступ к папке\n' + str(path.parent)
        messagebox.showerror('PRIME', text, parent=root)
        root.destroy()
        return 1
    except (sqlite3.Error, pnr.Failure):
        messagebox.showerror('PRIME', 'Не удалось открыть базу. Сохраните её копию и проверьте доступ к файлу\n' + str(path), parent=root)
        root.destroy()
        return 1
    try:
        Window(root, service)
        root.update_idletasks()
        w, h = root.winfo_reqwidth(), root.winfo_reqheight()
        root.geometry('+%d+%d' % (max(0,(root.winfo_screenwidth()-w)//2), max(0,(root.winfo_screenheight()-h)//2)))
        root.deiconify()
        root.mainloop()
    finally:
        service.close()
    return 0


def self_test(gui=True):
    """Use an ephemeral loopback port and temporary storage. Do not load any user files."""
    import tempfile
    import http.client
    import json
    def check(value):
        if not value:
            raise RuntimeError('Smoke test failed')
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / 'Проверка' / 'pnr.sqlite3'
        secret = secrets.token_urlsafe(24)
        for initial in (True, False):
            service = Service(path, 0)
            root = None
            try:
                check(service.first == initial)
                if gui:
                    root = tk.Tk()
                    root.withdraw()
                    win = Window(root, service, testing=True)
                    if initial:
                        win.fields[0].insert(0, secret)
                        win.fields[1].insert(0, secret+'x')
                        win.submit_button.invoke()
                        check(service.first and not service.thread)
                        win.fields[1].insert(0, secret)
                        win.submit_button.invoke()
                    root.update_idletasks()
                else:
                    if initial:
                        service.setup(secret, secret)
                    service.start()
                check(service.thread and service.thread.is_alive())
                def query(route, payload=None):
                    conn = http.client.HTTPConnection('127.0.0.1', service.server.server_port, timeout=5)
                    try:
                        if payload is None:
                            conn.request('GET', route)
                        else:
                            conn.request('POST', route, json.dumps(payload),
                                {'Content-Type':'application/json','X-DeviceScanner':'1'})
                        res = conn.getresponse()
                        return res.status, res.read()
                    finally:
                        conn.close()
                for route in ('/admin', '/admin.js', '/admin.css', '/join', '/'):
                    status, raw = query(route)
                    check(status == 200 and len(raw) > 400)
                check(query('/api/list', {})[0] == 401)
                status, raw = query('/api/login', {'login':'admin', 'password':secret})
                check(status == 200 and json.loads(raw)['role']=='admin')
            finally:
                service.close()
                if root:
                    root.destroy()


if __name__ == '__main__':
    if sys.argv[1:] == ['--self-test']:
        try:
            self_test()
        except Exception:
            if sys.stderr is not None:
                import traceback
                traceback.print_exc()
            sys.exit(2)
        sys.exit(0)
    sys.exit(run())
