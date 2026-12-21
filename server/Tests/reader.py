"""Exercise the local Windows reader without contacting Rubetek."""
import http.client
from pathlib import Path
import sys
import threading
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import desktop


class ReaderTest(unittest.TestCase):
    def test_local_reader(self):
        server = desktop.ThreadingHTTPServer(('127.0.0.1', 0), desktop.Reader)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        def get(path, headers=None):
            c = http.client.HTTPConnection(*server.server_address, timeout=3)
            c.request('GET', path, headers={'Host': desktop.ADDRESS, **(headers or {})})
            r = c.getresponse()
            result = (r.status, r.read())
            c.close()
            return result
        try:
            with patch.object(desktop, 'rubetek', return_value=b'<b>HEX: AB1234</b>') as read:
                self.assertEqual(get(desktop.PAGE)[1], (desktop.ROOT/'App'/'DeviceScanner.html').read_bytes())
                self.assertEqual(get('/App/Info.plist')[0], 404)
                self.assertEqual(get(desktop.PAGE, {'Host': 'example.invalid'})[0], 403)
                url = '/rubetek/0000000001234567'
                self.assertEqual(get(url)[0], 403)
                headers = {'X-DeviceScanner': '1'}
                self.assertEqual(get(url, {**headers, 'Sec-Fetch-Site': 'cross-site'})[0], 403)
                self.assertEqual(get('/rubetek/abc', headers)[0], 404)
                self.assertEqual(get(url, headers), (200, b'<b>HEX: AB1234</b>'))
                read.assert_called_once_with('0000000001234567')
        finally:
            server.shutdown()
            server.server_close()
            thread.join()


if __name__ == '__main__':
    unittest.main()
