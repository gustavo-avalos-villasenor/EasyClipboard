import hashlib, importlib.machinery, importlib.util, io, os, tempfile, threading, unittest
from types import SimpleNamespace
loader=importlib.machinery.SourceFileLoader('clipboard_server',os.path.join(os.path.dirname(__file__),'clipboard-secret-server'))
s=importlib.util.module_from_spec(importlib.util.spec_from_loader(loader.name,loader)); loader.exec_module(s)
class NoClose(io.BytesIO):
    def close(self): pass
class FakeSocket:
    def __init__(self,raw): self.reader=io.BytesIO(raw); self.writer=NoClose()
    def makefile(self,mode,*a,**k): return self.reader if 'r' in mode else self.writer
    def sendall(self,data): self.writer.write(data)
    def setsockopt(self,*a): pass
class Contract(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.app=s.Application(os.path.join(self.tmp.name,'test.sqlite')); self.token='x'*43
        with s.connect(self.app.path) as db: db.execute('INSERT INTO tokens(name,token_hash) VALUES (?,?)',('test',hashlib.sha256(self.token.encode()).digest()))
    def tearDown(self): self.tmp.cleanup()
    def req(self,method,path='/v1/clipboard/blob',body=b'',headers=None):
        h={'Host':'localhost','Authorization':'Bearer '+self.token,'Connection':'close'};h.update(headers or {})
        if method=='PUT': h.setdefault('Content-Type','application/octet-stream');h.setdefault('Content-Length',str(len(body)))
        raw=(method+' '+path+' HTTP/1.1\r\n'+''.join(k+': '+v+'\r\n' for k,v in h.items())+'\r\n').encode()+body
        sock=FakeSocket(raw);s.Handler(sock,('127.0.0.1',1),SimpleNamespace(app=self.app))
        head,data=sock.writer.getvalue().split(b'\r\n\r\n',1); lines=head.decode().split('\r\n')
        return int(lines[0].split()[1]),dict(line.split(': ',1) for line in lines[1:]),data
    def test_auth(self):
        self.assertEqual(self.req('GET',headers={'Authorization':'Bearer invalid'})[0],401)
        self.assertEqual(self.req('GET','/health',headers={'Authorization':''})[0],200)
    def test_preconditions(self):
        self.assertEqual(self.req('PUT',body=b'a')[0],428);self.assertEqual(self.req('GET')[0],404)
        code,h,_=self.req('PUT',body=b'\x00secret\xff',headers={'If-None-Match':'*'});self.assertEqual(code,201);tag=h['ETag']
        code,h,body=self.req('GET');self.assertEqual((code,body,h['Content-Type']),(200,b'\x00secret\xff','application/octet-stream'))
        self.assertEqual(self.req('GET',headers={'If-None-Match':tag})[0],304)
        code,h,_=self.req('PUT',body=b'b',headers={'If-None-Match':'*'});self.assertEqual((code,h['ETag']),(412,tag))
        code,h,_=self.req('PUT',body=b'b',headers={'If-Match':tag});self.assertEqual(code,200);self.assertNotEqual(h['ETag'],tag)
        code,h2,_=self.req('PUT',body=b'c',headers={'If-Match':tag});self.assertEqual((code,h2['ETag']),(412,h['ETag']))
    def test_size(self):
        self.assertEqual(self.req('PUT',body=b'x'*(s.MAX_SIZE+1),headers={'If-None-Match':'*'})[0],413)
        self.assertEqual(self.req('PUT',body=b'x'*s.MAX_SIZE,headers={'If-None-Match':'*'})[0],201)
    def test_race(self):
        _,h,_=self.req('PUT',body=b'a',headers={'If-None-Match':'*'});tag=h['ETag'];barrier=threading.Barrier(12);out=[]
        def worker(i): barrier.wait();out.append(self.app.put(str(i).encode(),'test',tag,None)[0])
        ts=[threading.Thread(target=worker,args=(i,)) for i in range(12)]
        for t in ts:t.start()
        for t in ts:t.join()
        self.assertEqual(sum(out),1)
    def test_retention_and_event(self):
        import queue
        q=queue.Queue();self.app.subscribers.add(q);ok,tag=self.app.put(b'0','test',None,'*');self.assertTrue(ok);self.assertEqual(q.get_nowait(),('changed',tag))
        for i in range(13): ok,tag=self.app.put(str(i).encode(),'test',tag,None);self.assertTrue(ok)
        with s.connect(self.app.path) as db: self.assertEqual(db.execute('SELECT count(*) FROM revisions').fetchone()[0],11)
    def test_live(self):
        import queue
        q=queue.Queue();self.app.subscribers.add(q)
        self.assertEqual(self.req('GET','/v1/clipboard/live')[0],404)
        code,h,_=self.req('PUT','/v1/clipboard/live',body=b'one');self.assertEqual(code,200);tag=h['ETag']
        self.assertEqual(q.get_nowait(),('live',tag))
        code,h,body=self.req('GET','/v1/clipboard/live');self.assertEqual((code,body,h['ETag']),(200,b'one',tag))
        self.assertEqual(self.req('GET','/v1/clipboard/live',headers={'If-None-Match':tag})[0],304)
        code,h2,_=self.req('PUT','/v1/clipboard/live',body=b'two');self.assertEqual(code,200)
        self.assertEqual(self.req('PUT','/v1/clipboard/live',body=b'x',headers={'If-Match':tag})[0],412)
        self.assertEqual(self.req('PUT','/v1/clipboard/live',body=b'x',headers={'If-None-Match':'*'})[0],400)
        self.assertEqual(self.req('PUT','/v1/clipboard/live',body=b'x'*(s.MAX_SIZE+1))[0],413)
        self.assertEqual(self.req('GET')[0],404)  # pins blob untouched
        with s.connect(self.app.path) as db: self.assertEqual(db.execute('SELECT count(*) FROM live').fetchone()[0],1)

class TokenCliTest(unittest.TestCase):
    def test_create_executable_stdout_and_duplicate(self):
        import subprocess
        executable = os.path.join(os.path.dirname(__file__), 'clipboard-secret-server')
        with tempfile.TemporaryDirectory() as d:
            db_path = os.path.join(d, 'tokens.sqlite')
            cmd = [executable, '--db', db_path, 'token', 'create', '--name', 'windows-1']
            result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            self.assertEqual(result.returncode, 0)
            self.assertEqual(result.stderr, b'')
            self.assertEqual(result.stdout.count(b'\n'), 1)
            self.assertTrue(result.stdout.endswith(b'\n'))
            token = result.stdout[:-1]
            self.assertGreaterEqual(len(token), 43)
            with s.connect(db_path) as db:
                stored = db.execute('SELECT token_hash FROM tokens WHERE name=?', ('windows-1',)).fetchone()
            self.assertEqual(stored[0], hashlib.sha256(token).digest())
            duplicate = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)
            self.assertNotEqual(duplicate.returncode, 0)
            self.assertEqual(duplicate.stdout, b'')

    def test_create_failed_output_removes_token(self):
        import subprocess
        if not os.path.exists('/dev/full'):
            self.skipTest('/dev/full unavailable')
        executable = os.path.join(os.path.dirname(__file__), 'clipboard-secret-server')
        with tempfile.TemporaryDirectory() as d, open('/dev/full', 'wb') as out:
            db_path = os.path.join(d, 'tokens.sqlite')
            result = subprocess.run([executable, '--db', db_path, 'token', 'create', '--name', 'test'], stdout=out, stderr=subprocess.PIPE)
            self.assertNotEqual(result.returncode, 0)
            with s.connect(db_path) as db:
                self.assertIsNone(db.execute('SELECT 1 FROM tokens WHERE name=?', ('test',)).fetchone())

if __name__ == '__main__':
    unittest.main()
