// REK single-channel Kick chat relay. Node 20+; run behind a trusted HTTPS proxy.
import http from 'node:http';
import { createPublicKey, verify, timingSafeEqual } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const TTL=120000, WINDOW=300000;
const clean=(v,max)=>typeof v==='string'?v.replace(/[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/g,'').slice(0,max):'';
const equal=(a,b)=>{const x=Buffer.from(a),y=Buffer.from(b);return x.length===y.length&&timingSafeEqual(x,y)};
export function verifyEvent(headers,body,key,now=Date.now()){
  const id=headers['kick-event-message-id'],stamp=headers['kick-event-message-timestamp'],sig=headers['kick-event-signature'];
  if(typeof id!=='string'||!id||id.length>128||typeof stamp!=='string'||typeof sig!=='string'||sig.length>4096||!Number.isFinite(Date.parse(stamp))||Math.abs(now-Date.parse(stamp))>WINDOW)return false;
  return verify('RSA-SHA256',Buffer.concat([Buffer.from(id+'.'+stamp+'.'),body]),key,Buffer.from(sig,'base64'));
}
export function createHistory(channel,clock=Date.now){
  const messages=new Map(),seen=new Map();
  function purge(){const now=clock();for(const [id,m]of messages)if(now-m.at>TTL)messages.delete(id);for(const [id,at]of seen)if(now-at>WINDOW*2)seen.delete(id)}
  return {
    accept(id,type,data){
      purge();
      if(String(data.broadcaster?.user_id)!==channel)return 403;
      if(seen.has(id))return 200;
      if(seen.size>=10000)return 429;
      seen.set(id,clock());
      if(type==='chat.message.sent'){
        const mid=clean(data.message_id,256),text=clean(data.content,500),author=clean(data.sender?.username,80);
        if(mid&&text&&!messages.has(mid))messages.set(mid,{id:mid,author,text,at:clock(),sender:String(data.sender?.user_id??'')});
        while(messages.size>30)messages.delete(messages.keys().next().value);
      }else if(type==='moderation.banned'){
        const sender=String(data.banned_user?.user_id??'');
        if(sender)for(const [mid,m]of messages)if(m.sender===sender)messages.delete(mid);
      }else if(type==='livestream.status.updated'&&data.is_live===false)messages.clear();
      return 200;
    },
    snapshot(){purge();return [...messages.values()].map(({id,author,text})=>({id,author,text}))}
  };
}
async function hostedKey(){
  const r=await fetch('https://api.kick.com/public/v1/public-key',{signal:AbortSignal.timeout(5000),redirect:'error'});
  if(!r.ok)throw Error('key unavailable');
  const reader=r.body.getReader(),parts=[];let total=0;
  try{for(;;){const {done,value}=await reader.read();if(done)break;total+=value.length;if(total>32768)throw Error('key too large');parts.push(Buffer.from(value))}}finally{await reader.cancel().catch(()=>{})}
  const text=Buffer.concat(parts).toString();
  const o=text.trim().startsWith('{')?JSON.parse(text):null;
  return createPublicKey(o?(o.data?.public_key??o.public_key):text);
}
export function relay(channel,token,loadKey=hostedKey){
  if(!/^\d+$/.test(channel||'')||!/^[A-Za-z0-9_-]{32,256}$/.test(token||''))throw Error('Configure broadcaster ID and strong read token');
  const history=createHistory(channel);let key=null,loaded=0,pending=null;
  async function publicKey(){
    if(key&&Date.now()-loaded<60000)return key;
    if(!pending)pending=loadKey().then(k=>{key=k;loaded=Date.now();return k}).finally(()=>pending=null);
    return pending;
  }
  function send(res,status,data){res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'});res.end(JSON.stringify(data))}
  const server=http.createServer(async(req,res)=>{
    try{
      if(req.method==='GET'&&req.url==='/messages'){
        if(!equal(req.headers.authorization||'','Bearer '+token))return send(res,401,{error:'unauthorized'});
        return send(res,200,{messages:history.snapshot()});
      }
      if(req.method!=='POST'||req.url!=='/kick/webhook')return send(res,404,{error:'not found'});
      const h=req.headers;
      if(h['kick-event-version']!=='1')return send(res,400,{error:'version'});
      const parts=[];let size=0;
      for await(const chunk of req){size+=chunk.length;if(size>65536)throw Error('too large');parts.push(chunk)}
      const body=Buffer.concat(parts);
      if(!verifyEvent(h,body,await publicKey()))return send(res,401,{error:'signature'});
      const data=JSON.parse(body.toString('utf8'));
      const status=history.accept(h['kick-event-message-id'],h['kick-event-type'],data);
      return send(res,status,{ok:status===200});
    }catch{if(!res.headersSent)send(res,503,{error:'relay unavailable'});else res.end()}
  });
  server.requestTimeout=15000;server.headersTimeout=10000;server.maxConnections=64;
  return server;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(process.argv[1]).href){
  relay(process.env.KICK_BROADCASTER_ID,process.env.REK_CHAT_READ_TOKEN).listen(Number(process.env.PORT||8787),'127.0.0.1');
}
