import { test } from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, sign } from 'node:crypto';
import { once } from 'node:events';
import { verifyEvent, createHistory, relay } from './server.mjs';

const {publicKey,privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
const channel='42', token='abcdefghijklmnopqrstuvwxyz0123456789';
function signed(body,id='event-1',now=Date.now(),type='chat.message.sent'){
  const stamp=new Date(now).toISOString();
  const signature=sign('RSA-SHA256',Buffer.concat([Buffer.from(id+'.'+stamp+'.'),body]),privateKey).toString('base64');
  return {'kick-event-message-id':id,'kick-event-message-timestamp':stamp,'kick-event-signature':signature,'kick-event-type':type,'kick-event-version':'1'};
}
const message=(id='m1',user=9)=>({broadcaster:{user_id:42},sender:{user_id:user,username:'viewer'},message_id:id,content:'hello'});
test('signature covers raw payload, ID and timestamp and expires',()=>{
  const now=Date.now(),body=Buffer.from(JSON.stringify(message())),h=signed(body,'event-1',now);
  assert.equal(verifyEvent(h,body,publicKey,now),true);
  assert.equal(verifyEvent(h,Buffer.concat([body,Buffer.from(' ')]),publicKey,now),false);
  assert.equal(verifyEvent({...h,'kick-event-message-id':'other'},body,publicKey,now),false);
  assert.equal(verifyEvent(h,body,publicKey,now+300001),false);
  assert.equal(verifyEvent({},body,publicKey,now),false);
});
test('history rejects other channels, deduplicates, expires and caps messages',()=>{
  let now=1000; const h=createHistory(channel,()=>now);
  assert.equal(h.accept('wrong','chat.message.sent',{...message(),broadcaster:{user_id:99}}),403);
  assert.equal(h.accept('a','chat.message.sent',message()),200);
  h.accept('a','chat.message.sent',message('m2'));
  h.accept('b','chat.message.sent',message());
  assert.equal(h.snapshot().length,1);
  for(let i=0;i<35;i++)h.accept('e'+i,'chat.message.sent',message('x'+i,i));
  assert.equal(h.snapshot().length,30);
  assert.equal(h.snapshot()[0].id,'x5');
  h.accept('ban','moderation.banned',{broadcaster:{user_id:42},banned_user:{user_id:5}});
  assert.equal(h.snapshot().some(m=>m.id==='x5'),false);
  now+=120001;
  assert.deepEqual(h.snapshot(),[]);
  h.accept('fresh','chat.message.sent',message());
  h.accept('end','livestream.status.updated',{broadcaster:{user_id:42},is_live:false});
  assert.deepEqual(h.snapshot(),[]);
});
test('loopback HTTP relay authenticates polling and signed webhooks',async(t)=>{
  const server=relay(channel,token,async()=>publicKey);
  server.listen(0,'127.0.0.1');await once(server,'listening');
  t.after(()=>{server.closeAllConnections();return new Promise(resolve=>server.close(resolve));});
  const base='http://127.0.0.1:'+server.address().port;
  const read=()=>fetch(base+'/messages',{headers:{authorization:'Bearer '+token}});
  assert.equal((await fetch(base+'/messages')).status,401);
  assert.equal((await fetch(base+'/wrong')).status,404);
  const body=Buffer.from(JSON.stringify(message()));
  const headers={...signed(body),'content-type':'application/json'};
  const post=(payload,h=headers)=>fetch(base+'/kick/webhook',{method:'POST',headers:h,body:payload});
  assert.equal((await post(Buffer.concat([body,Buffer.from(' ')]))).status,401);
  assert.equal((await post(body)).status,200);
  assert.equal((await post(body)).status,200);
  const res=await read();
  assert.equal(res.status,200);
  assert.equal(res.headers.get('cache-control'),'no-store');
  assert.deepEqual(await res.json(),{messages:[{id:'m1',author:'viewer',text:'hello'}]});
});
