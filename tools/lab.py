"""Hermes wire fixture. Loopback only. Test tokens only. Never log prompts."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit
import json,time,uuid,threading
runs={}
lock=threading.Lock()
posts=0
text="""可以，我建议先做一杯 **冰手冲**，准备起来很快。

- 咖啡豆 20 克，研磨稍细
- 分享壶放入 100 克冰块
- 用 200 克热水分三次注入

等咖啡完全滴完，轻轻摇匀就好。喜欢果香的话，可以换成浅烘的豆子。"""
class H(BaseHTTPRequestHandler):
 def log_message(self,*args): pass
 def write_json(self,status,o):
  self.send_response(status)
  self.send_header("Content-Type","application/json")
  self.end_headers()
  self.wfile.write(json.dumps(o,ensure_ascii=False).encode())
 def init(self):
  self.p=urlsplit(self.path).path
  if self.p in ['/v1/health','/health']:
   self.write_json(200,{"platform":"hermes-agent","status":"ok"})
   return False
  if self.headers.get("Authorization")!='Bearer lab-only':
   self.write_json(401,{"error":"auth"})
   return False
  return True
 def send_sse(self,d,i=None,name=None):
  try:
   frame=""
   if i is not None:frame+=f"id: {i}\n"
   if name:frame+=f"event: {name}\n"
   frame+="data: "+(json.dumps(d,ensure_ascii=False) if not isinstance(d,str) else d)+"\n\n"
   self.wfile.write(frame.encode())
   self.wfile.flush()
  except (ConnectionError,BrokenPipeError): pass
 def stream(self):
  self.send_response(200)
  self.send_header("Content-Type","text/event-stream; charset=utf-8")
  self.end_headers()
 def do_GET(self):
  if not self.init():return
  if self.p=='/v1/capabilities':
   return self.write_json(200,{"platform":"hermes-agent","model":"hermes-agent","features":{"run_submission":True,"run_events_sse":True,"run_status":True,"runs_idempotency":{"supported":True}}})
  if self.p=='/v1/models':return self.write_json(200,{"data":[{"id":"hermes-agent"}]})
  if self.p=='/stats':return self.write_json(200,{"posts":posts,"runs":len(runs)})
  if self.p.startswith('/v1/runs/'):
   rid=self.p.split('/')[3]
   r=runs.get(rid)
   if not r: return self.write_json(404,{})
   if not self.p.endswith('events'):
    if r['q']=='sleep-gap':
     r['checks']=r.get('checks',0)+1
     if r['checks']<=5: return self.write_json(503,{})
    o={"run_id":rid,"status":r['status']}
    if o['status']=='completed':o["output"]=r['response']
    if o['status']=='waiting_for_approval':o["approval"]=r['events'][-1]
    return self.write_json(200,o)
   i=int(self.headers.get("Last-Event-ID","-1"))+1
   self.stream()
   if r['q'] in ('drop','sleep-gap') and i==0:
    self.send_sse({'event':'message.delta','delta':'先收到一段'},0)
    return
   for _ in range(3000):
    while i<len(r['events']):
     e=r['events'][i]
     self.send_sse(e,i)
     i+=1
     if e['event'] in ('run.completed','run.cancelled','run.failed'):return
    time.sleep(.03)
   return
  self.write_json(404,{})
 def do_POST(self):
  global posts
  if not self.init():return
  o=json.loads(self.rfile.read(int(self.headers.get('content-length','0'))))
  if self.p=='/v1/runs':
   if 'input' not in o or not o.get('session_id') or 'messages' in o: return self.write_json(400,{})
   posts+=1
   rid="run_"+uuid.uuid4().hex
   q=o['input']
   response=text
   if q in ("hello","hi","Hello"):response="你好！我是 **Hermes**。想一起做点什么？"
   if q=="context":response='context-ok' if len(o.get('conversation_history',[]))>=2 else 'no-history'
   if q in ('drop','sleep-gap'):response="中断后完整取回，没有二次发送。"
   if q=="big":response="## 一份长清单\n\n"+"\n\n".join(str(i)+". "+text for i in range(28))
   if q in ("tools20", "tools20long"):
    response="## 清单已经整理好了\n\n一共整理了 **20 条样例**，其中 1 条没有通过校验。\n\n- 已完成 19 条\n- 待复核 1 条"
    if q=="tools20long":response+="\n\n"+"\n\n".join(f"### 样例 {i+1}\n\n"+text for i in range(18))
   if q=="note-only":response="记录已整理。"
   if q=="approve":response="测试操作已确认。"
   if q=="slow":response="任务已完整完成。"
   if q.startswith("停"):response="任务已停止。"
   if q=="code":response="### Python 示例\n\n可以用下面这段代码试试。\n\n"+"```python\nfor i in range(10):\n    print('hello', i)\n```\n\n| 名称 | 数值 |\n|---|---|\n| 时间 | 12 ms |\n| 大小 | 15 KB |"
   r=runs[rid]=dict(q=q,response=response,status='running',events=[{'event':'run.started','run_id':rid}])
   self.write_json(202,{"run_id":rid,"status":"queued"})
   def flow():
    def send(e,**args):r["events"].append(dict(event=e,run_id=rid,**args))
    if q=='approve':
     r['status']='waiting_for_approval'
     send('approval.request',command="echo demo",request_id="test",choices=["once","session","deny"])
     for i in range(1200):
      if r["status"]!="waiting_for_approval":break
      time.sleep(.1)
    if q=='tool':
     send('tool.started',tool='calculator')
     time.sleep(.55)
     send('tool.completed',tool='calculator',preview='2 + 2 = 4')
    if q in ("tools20","tools20long","note-only"):
     send('reasoning.available',text="这是仅用于界面回归的演示记录。")
    if q in ("tools20","tools20long"):
     for j in range(20):
      name=['读取样例','校验记录','生成摘要','更新清单'][j%4]
      preview=f"样例 {j+1:02d} · 本地测试数据"
      if j%4==0:preview+="\n"+"\n".join(f"第 {k+1} 行：检查示例中的字段和格式。" for k in range(25))
      if j==2:preview="有一个字段需要重新确认。"
      send('tool.started',tool=name,tool_call_id=f"call-{j}")
      send('tool.failed' if j==2 else 'tool.completed',tool=name,tool_call_id=f"call-{j}",preview=preview)
    if q=='slow':time.sleep(25)
    if q in ('drop','sleep-gap'):time.sleep(1)
    if q=='failure':
     send("run.failed",output="已收到部分结果",partial=True)
     r['status']='failed';return
    step=220 if q=='tools20long' else 30 if q=='big' else 5
    for i in range(0,len(response),step):
     if r['status']=='cancelled':return
     send('message.delta',delta=response[i:i+step])
     time.sleep(.04 if q!='drop' else .18)
    send("run.completed",output=response,completed=True)
    r["status"]="completed"
   threading.Thread(target=flow,daemon=True).start()
   return
  if self.p.startswith('/v1/runs/'):
   rid=self.p.split('/')[3];r=runs[rid]
   if self.p.endswith('stop'):
    r['status']='cancelled'
    r['events'].append({"event":"run.cancelled","run_id":rid})
    return self.write_json(200,{"status":"cancelled"})
   if self.p.endswith('approval') and o.get("request_id")=="test" and o.get("choice") in ('once','session','deny'):
    r["status"]="running";r['events'].append({"event":"approval.responded","run_id":rid})
    return self.write_json(200,{"resolved":1})
  if self.p=='/v1/chat/completions':
   self.stream()
   q=o["messages"][-1]["content"]
   self.send_sse({"choices":[{"delta":{"content":"普通流式"}}]})
   time.sleep(.2)
   if q=="abort":return
   self.send_sse({"choices":[{"delta":{"content":"对话成功。"}}]})
   self.send_sse("[DONE]")
   return
  self.write_json(404,{})
ThreadingHTTPServer(('127.0.0.1',18642),H).serve_forever()
