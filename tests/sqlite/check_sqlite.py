#!/usr/bin/env python3
"""Real JDBC persistence + actual HTTP ledger; external networking only via resolve."""
import argparse
import json
import os
from pathlib import Path
import queue
import signal
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[2]
CLI = ROOT / 'bin' / ('sprig.cmd' if os.name == 'nt' else 'sprig')
# java.exe reads its command line in the Windows ANSI code page, so a
# non-ASCII path argument must be one that code page can carry.
NON_ASCII = '世界'
if os.name == 'nt':
    import ctypes
    _code_page = ctypes.windll.kernel32.GetACP()
    for _sample in ('世界', 'café', 'Ωμέγα', 'Привет'):
        try:
            _sample.encode(f'cp{_code_page}')
            NON_ASCII = _sample
            break
        except (LookupError, UnicodeEncodeError):
            pass


def command(project, *args):
    result = subprocess.run([str(CLI), *map(str,args)], cwd=project, text=True,
                            encoding='utf-8', capture_output=True, timeout=120)
    assert result.returncode == 0, (args, result.stdout, result.stderr)
    return result.stdout


class Server:
    def __init__(self, project, database):
        self.proc = subprocess.Popen([str(CLI),'run','--offline','--',str(database),'0'],cwd=project,
                                     stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',
                                     start_new_session=os.name!='nt')
        self.lines = queue.Queue()
        self.transcript = []
        def pump():
            for line in self.proc.stdout:
                self.transcript.append(line)
                self.lines.put(line)
            self.lines.put(None)
        threading.Thread(target=pump,daemon=True).start()
        deadline=time.monotonic()+90
        while time.monotonic()<deadline:
            try:line=self.lines.get(timeout=min(1,max(.01,deadline-time.monotonic())))
            except queue.Empty:continue
            if line is None:break
            if line.startswith('LEDGER_READY '):
                self.url='http://127.0.0.1:'+line.split()[1]
                return
        self.close()
        raise AssertionError('Server did not become ready:\n'+''.join(self.transcript))
    def close(self):
        if self.proc.poll() is None:
            if os.name == 'nt':
                subprocess.run(['taskkill','/PID',str(self.proc.pid),'/T','/F'],capture_output=True)
            else:
                os.killpg(self.proc.pid,signal.SIGTERM)
            try:self.proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                if os.name == 'nt':
                    subprocess.run(['taskkill','/PID',str(self.proc.pid),'/T','/F'],capture_output=True)
                else:
                    try:os.killpg(self.proc.pid,signal.SIGKILL)
                    except ProcessLookupError:pass
                self.proc.kill();self.proc.wait(timeout=10)
        self.proc.stdout.close()
    def request(self,method,path,value=None,raw=None):
        data=json.dumps(value,ensure_ascii=False).encode('utf-8') if value is not None else raw
        req=urllib.request.Request(self.url+path,data=data,method=method,headers={'Content-Type':'application/json','Origin':'http://localhost:5173'})
        try:response=urllib.request.urlopen(req,timeout=10)
        except urllib.error.HTTPError as error:response=error
        with response:
            body=response.read().decode('utf-8')
            value=json.loads(body) if response.headers.get('Content-Type','').startswith('application/json') else body
            return response.status,value,response.headers


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--offline',action='store_true');args=parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='sprig SQLite integration space ') as temp:
        work=Path(temp)
        for name in ('sprig-sqlite','sprig-web'):
            shutil.copytree(ROOT/'libraries'/name,work/'libraries'/name)
        for name in ('sqlite','ledger'):
            shutil.copytree(ROOT/'examples'/name,work/'examples'/name,ignore=shutil.ignore_patterns('sprig.lock','*.sqlite','*.sqlite-*','sprig-build'))
        sqlite=work/'examples/sqlite'; ledger=work/'examples/ledger'
        for project in (sqlite,ledger):
            resolved=json.loads(command(project,'resolve',*(['--offline'] if args.offline else []),'--json'))
            assert resolved['exitCode']==0
            lock=(project/'sprig.lock').read_bytes()
            command(project,'resolve','--offline')
            assert (project/'sprig.lock').read_bytes()==lock,'offline lock changed'
            checked=json.loads(command(project,'check','--offline','--json'))
            assert checked['diagnostics']==[]
        deps=json.loads(command(sqlite,'deps','--json'))['jvmDependencies']
        assert any(d['group']=='org.xerial' and d['version']=='3.46.1.0' and d['resolved'] for d in deps)
        assert 'lock-version = 5' in (sqlite/'sprig.lock').read_text()
        checked=json.loads(command(sqlite,'check','--offline','--json'))
        classpath=os.pathsep.join([str(ROOT/'build/sprig-compiler.jar'),*checked['environment']['classpath']])
        classes=work/'probe classes';classes.mkdir()
        subprocess.run(['javac','--release','17','-cp',classpath,'-d',str(classes),*(str(ROOT/f'runtime/src/main/java/sprig/runtime/{name}.java') for name in ['SprigError','SprigBytes','NonNull']),*map(str,(ROOT/'runtime/src/main/java/sprig/runtime/sqlite').glob('*.java')),str(ROOT/'tests/sqlite/AdapterProbe.java'),str(ROOT/'tests/sqlite/TransactionProbe.java')],check=True)
        subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',os.pathsep.join([str(classes),classpath]),'AdapterProbe',str(work/f'adapter {NON_ASCII}.sqlite')],check=True)
        subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',os.pathsep.join([str(classes),classpath]),'sprig.runtime.sqlite.TransactionProbe',str(work/'transactions.sqlite')],check=True)
        path=work/'demo notes.sqlite'
        assert command(sqlite,'run','--offline','--',path)=='persisted notes=1\n'
        assert command(sqlite,'run','--offline','--',path)=='persisted notes=2\n'
        assert command(sqlite,'run','src/transfer.spr','--offline','--',work/'transfer.sqlite')=='checking balance=750\n'
        assert command(sqlite,'run','src/transfer.spr','--offline','--',work/'transfer.sqlite')=='checking balance=500\n'
        # The Sprig API: every Rows accessor that can fail declares throws Error,
        # and an SQL text with a second statement is an Error instead of half a run.
        api=json.loads(command(sqlite,'api','@sqlite/sqlite.spr','--json'))
        api_text=command(sqlite,'api','@sqlite/sqlite.spr')
        assert api_text.count('parameters: List[Parameter] = default') == 4, api_text
        for owner in ("Database", "Transaction"):
            cls = next(d for d in api["declarations"] if d["name"] == owner)
            for name in ("query", "execute"):
                method = next(m for m in cls["methods"] if m["name"] == name)
                sql, values = method["parameters"]
                assert not sql.get("hasDefault", False) and values.get("hasDefault") is True, method
        rows=next(d for d in api['declarations'] if d['name']=='Rows')
        assert {m['name']:m.get('throws') for m in rows['methods']}=={'size':None,'is_null':['Error'],'integer':['Error'],'text':['Error'],'blob':['Error'],'boolean':['Error']},rows['methods']
        shutil.copy(ROOT/'tests/sqlite/blobs.spr',sqlite/'src/blobs.spr')
        output=command(sqlite,'run','src/blobs.spr','--offline','--',work/'binary.sqlite')
        assert output.splitlines() == ['text rejected','null rejected'], output
        shutil.copy(ROOT/'tests/sqlite/contract.spr',sqlite/'src/contract.spr')
        lines=command(sqlite,'run','src/contract.spr','--offline','--',work/'contract.sqlite').splitlines()
        multiple='Error: SQL holds 2 statements; use one statement per SQL text, or a migration for a script'
        none='Error: SQL holds no statement; use one statement per SQL text'
        assert lines==['null','not null','Error: Unknown query column: missing','Error: Query row index out of bounds',
                       multiple,multiple,multiple,'ran 1','ran 2',none,none,none,none,'ran 0',
                       'Error: Unsupported SQLite result type REAL in column amount; select INTEGER, TEXT or BLOB values, or CAST the value',
                       'ran 0','ran 150','Error: Cannot open SQLite database: the path is not valid',
                       '7 seven true','8 eight false'],lines
        # int, text, blob and bool are functions of the module, one for each case of Parameter that holds a value.
        helpers={d['name']:d for d in api['declarations'] if d['name'] in ('int','text','blob','bool')}
        assert {name:(d['kind'],d['parameters'][0]['type'],d['result'],d.get('throws')) for name,d in helpers.items()}=={'int':('function','Int','Parameter',None),'text':('function','String','Parameter',None),'blob':('function','Bytes','Parameter',None),'bool':('function','Bool','Parameter',None)},helpers
        shutil.copy(ROOT/'tests/sqlite/transactions.spr',sqlite/'src/transactions.spr')
        output=command(sqlite,'run','src/transactions.spr','--offline','--',work/'sprig transactions.sqlite')
        assert output.endswith('3 passed, 0 failed\n'),output
        database=work/f'ledger {NON_ASCII}.sqlite';server=None
        try:
            server=Server(ledger,database)
            def request(method,path,value=None,expected=200,raw=None):
                status,body,headers=server.request(method,path,value,raw)
                assert status==expected,(method,path,status,body)
                assert headers.get('Access-Control-Allow-Origin')=='http://localhost:5173'
                return body
            assert request('GET','/api/accounts')==[]
            account=request('POST','/api/accounts',{'name':"Savings'); DROP TABLE accounts;-- 世界"},201)
            category=request('POST','/api/categories',{'name':'Salary'},201)
            assert request('GET','/api/accounts')==[account]
            assert request('GET','/api/categories')==[category]
            payload={'account_id':account['id'],'category_id':category['id'],'amount_minor':125099,'occurred_on':'2026-09-15','memo':'income 世界'}
            first=request('POST','/api/transactions',payload,201)
            second=request('POST','/api/transactions',dict(payload,amount_minor=-2599,memo='expense'),201)
            assert request('GET','/api/transactions')==[first,second]
            totals=request('GET','/api/statistics/monthly?month=2026-09')
            assert totals=={'month':'2026-09','count':2,'net_minor':122500,'income_minor':125099,'expense_minor':-2599}
            assert request('GET','/api/statistics/monthly?month=2026-10')['count']==0
            request('GET','/api/statistics/monthly?month=invalid',expected=400)
            request('POST','/api/accounts',{},400)
            request('POST','/api/accounts',{'name':None},400)
            request('POST','/api/accounts',{'name':False},400)
            request('POST','/api/accounts',{'name':''},400)
            request('POST','/api/accounts',raw=b'{broken',expected=400)
            for changes in ({'account_id':999},{'category_id':999},{'amount_minor':1.5},{'amount_minor':0},{'amount_minor':9223372036854775808},{'occurred_on':'2026-02-30'}):
                request('POST','/api/transactions',dict(payload,**changes),400)
            request('DELETE','/api/transactions/not-an-int',expected=400)
            request('DELETE','/api/transactions/9999',expected=404)
            document=request('GET','/openapi.json')
            assert document['openapi']=='3.0.3'
            assert document['info']['title']=='Sprig SQLite Ledger'
            assert len(document['paths'])==5
            post=document['paths']['/api/transactions']['post']
            assert post['requestBody']['content']['application/json']['schema']['properties']['amount_minor']['type']=='integer'
            assert '201' in post['responses']
            assert 'delete' in document['paths']['/api/transactions/{id}']
            monthly_parameters=document['paths']['/api/statistics/monthly']['get']['parameters']
            assert any(p['name']=='month' and p['in']=='query' and p['required'] for p in monthly_parameters)
            assert 'SwaggerUIBundle' in request('GET','/docs')
            request('GET','/missing',expected=404)
            request('DELETE','/api/transactions/'+str(second['id']),expected=204)
            assert request('GET','/api/transactions')==[first]
            server.close();server=None
            # A second JVM opens the same file: persistence is independent of process memory.
            server=Server(ledger,database)
            assert request('GET','/api/accounts')==[account]
            assert request('GET','/api/transactions')==[first]
            assert request('GET','/api/statistics/monthly?month=2026-09')['net_minor']==125099
        finally:
            if server:server.close()
    print('SQLite Sprig/locked Maven/offline persistence + real ledger HTTP/OpenAPI/restart PASS')


if __name__=='__main__':main()
