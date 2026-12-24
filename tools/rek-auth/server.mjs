// Experimental, self-hosted OAuth broker for REK. Node 20+; HTTPS reverse proxy required.
// Keep all provider secrets server-side; no persistence, no streaming of media through this server.
import http from 'node:http';
import { randomBytes, createHash } from 'node:crypto';

const origin=new URL(process.env.REK_AUTH_BASE_URL||'https://invalid.example');
if(origin.protocol!=='https:'||origin.pathname!=='/'||origin.search||origin.hash||origin.username||origin.password||origin.hostname==='invalid.example')throw Error('Configure HTTPS REK_AUTH_BASE_URL');
const cfg={
 youtube:{id:process.env.GOOGLE_CLIENT_ID,secret:process.env.GOOGLE_CLIENT_SECRET,auth:'https://accounts.google.com/o/oauth2/v2/auth',token:'https://oauth2.googleapis.com/token',scope:'https://www.googleapis.com/auth/youtube.force-ssl',pkce:true},
 twitch:{id:process.env.TWITCH_CLIENT_ID,secret:process.env.TWITCH_CLIENT_SECRET,auth:'https://id.twitch.tv/oauth2/authorize',token:'https://id.twitch.tv/oauth2/token',scope:'channel:read:stream_key channel:manage:broadcast',pkce:true},
 kick:{id:process.env.KICK_CLIENT_ID,secret:process.env.KICK_CLIENT_SECRET,auth:'https://id.kick.com/oauth/authorize',token:'https://id.kick.com/oauth/token',scope:'user:read channel:read channel:write streamkey:read',pkce:true},
 tiktok:{id:process.env.TIKTOK_CLIENT_KEY,secret:process.env.TIKTOK_CLIENT_SECRET,auth:'https://www.tiktok.com/v2/auth/authorize/',token:'https://open.tiktokapis.com/v2/oauth/token/',scope:'user.info.basic',pkce:false}
};
const sessions=new Map(),states=new Map(),starts=new Map();
const random=()=>randomBytes(32).toString('base64url');
const callback=p=>origin.origin+'/oauth/callback/'+p;
const expired=s=>Date.now()>s.deadline;
function remove(s){sessions.delete(s.handle);starts.delete(s.start);states.delete(s.state);s.access=null;s.status='closed';s.prepared=null}
const active=s=>sessions.get(s.handle)===s&&!expired(s);
function sweep(){for(const s of sessions.values())if(expired(s))remove(s)}
const timer=setInterval(sweep,30000);timer.unref();
function json(res,status,data){res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store','X-Content-Type-Options':'nosniff','Referrer-Policy':'no-referrer'});res.end(JSON.stringify(data))}
function page(res,ok){res.writeHead(ok?200:400,{'Content-Type':'text/html; charset=utf-8','Cache-Control':'no-store','Content-Security-Policy':"default-src 'none'; frame-ancestors 'none'",'Referrer-Policy':'no-referrer'});res.end('<!doctype html><meta charset=utf-8><title>REK</title><h1>REK</h1><p>'+(ok?'Authorization completed. Return to REK.':'Authorization failed. Return to REK and try again.')+'</p>')}
async function body(req){let n=0,parts=[];for await(const b of req){n+=b.length;if(n>8192)throw Error('request too large');parts.push(b)}return JSON.parse(Buffer.concat(parts).toString()||'{}')}
async function remote(url,opts={}){
 const r=await fetch(url,{...opts,redirect:'error',signal:AbortSignal.timeout(15000)});
 if(!r.ok)throw Error('provider rejected request');
 if(r.status===204)return {};
 const reader=r.body.getReader();let n=0,parts=[];
 try{for(;;){const {done,value}=await reader.read();if(done)break;n+=value.length;if(n>524288)throw Error('response too large');parts.push(Buffer.from(value))}}finally{await reader.cancel().catch(()=>{})}
 return JSON.parse(Buffer.concat(parts).toString());
}
function api(s,url,method='GET',data=null,extra={}){
 const headers={Authorization:'Bearer '+s.access,...extra};
 if(data!==null)headers['Content-Type']='application/json';
 return remote(url,{method,headers,...(data===null?{}:{body:JSON.stringify(data)})});
}
function twitch(s,url,method='GET',data=null){return api(s,'https://api.twitch.tv/helix/'+url,method,data,{'Client-Id':cfg.twitch.id})}
function google(s,url,method='GET',data=null){return api(s,'https://youtube.googleapis.com/youtube/v3/'+url,method,data)}
function kick(s,url,method='GET',data=null){return api(s,'https://api.kick.com/public/v1/'+url,method,data)}
async function identify(s){
 if(s.provider==='youtube'){const r=await google(s,'channels?part=snippet&mine=true');const ch=r.items?.[0];if(!ch?.id)throw Error('channel missing');s.channel=ch.id;return ch.snippet?.title||'YouTube'}
 if(s.provider==='twitch'){
  const validation=await remote('https://id.twitch.tv/oauth2/validate',{headers:{Authorization:'OAuth '+s.access}});
  if(validation.client_id!==cfg.twitch.id||!validation.user_id||!validation.scopes?.includes('channel:read:stream_key'))throw Error('invalid token');
  s.channel=validation.user_id;return validation.login||'Twitch';
 }
 if(s.provider==='kick'){const r=await kick(s,'channels');const ch=r.data?.[0];if(!ch?.broadcaster_user_id)throw Error('channel missing');s.channel=String(ch.broadcaster_user_id);return ch.slug||'Kick'}
 const r=await api(s,'https://open.tiktokapis.com/v2/user/info/?fields=open_id,display_name');const user=r.data?.user;
 if(!user?.open_id)throw Error('profile missing');s.channel=user.open_id;return user.display_name||'TikTok';
}
function validTarget(endpoint,key){
 if(typeof endpoint!=='string'||typeof key!=='string'||!/^rtmps:\/\/[A-Za-z0-9.-]+(?::\d+)?\/[A-Za-z0-9._~/-]+$/.test(endpoint)||!(/^[A-Za-z0-9._~+-]{1,512}$/).test(key))throw Error('unsupported destination');
 return {endpoint:endpoint.replace(/\/$/,''),key};
}
async function prepare(s,b){
 const title=typeof b.title==='string'?b.title.trim().slice(0,100):'';
 if(!title)throw Error('title required');
 if(s.provider==='twitch'){
  const id=encodeURIComponent(s.channel);
  await twitch(s,'channels?broadcaster_id='+id,'PATCH',{title});
  const r=await twitch(s,'streams/key?broadcaster_id='+id);
  return validTarget('rtmps://ingest.global-contribute.live-video.net/app',r.data?.[0]?.stream_key);
 }
 if(s.provider==='kick'){
  await kick(s,'channels','PATCH',{stream_title:title});
  const r=await kick(s,'channels');
  const ch=r.data?.find(c=>String(c.broadcaster_user_id)===s.channel);
  return validTarget(ch?.stream?.url,ch?.stream?.key);
 }
 if(s.provider!=='youtube')throw Error('LIVE entitlement not available');
 if(!['public','private','unlisted'].includes(b.privacy)||typeof b.madeForKids!=='boolean'||![480,720,1080].includes(b.resolution))throw Error('select privacy, audience and format');
 let stream=null,broadcast=null;
 try{
  stream=await google(s,'liveStreams?part=snippet,cdn,contentDetails','POST',{snippet:{title},cdn:{frameRate:'30fps',ingestionType:'rtmp',resolution:b.resolution+'p'},contentDetails:{isReusable:false}});
  const target=validTarget(stream.cdn?.ingestionInfo?.rtmpsIngestionAddress,stream.cdn?.ingestionInfo?.streamName);
  broadcast=await google(s,'liveBroadcasts?part=snippet,status,contentDetails','POST',{snippet:{title,description:String(b.description||'').slice(0,1000),scheduledStartTime:new Date().toISOString()},status:{privacyStatus:b.privacy,selfDeclaredMadeForKids:b.madeForKids},contentDetails:{enableAutoStart:true,enableAutoStop:true}});
  await google(s,'liveBroadcasts/bind?part=id,contentDetails&id='+encodeURIComponent(broadcast.id)+'&streamId='+encodeURIComponent(stream.id),'POST');
  return target;
 }catch(e){
  if(broadcast?.id)await google(s,'liveBroadcasts?id='+encodeURIComponent(broadcast.id),'DELETE').catch(()=>{});
  if(stream?.id)await google(s,'liveStreams?id='+encodeURIComponent(stream.id),'DELETE').catch(()=>{});
  throw e;
 }
}
const server=http.createServer(async(req,res)=>{
 sweep();
 let s=null;
 try{
  const u=new URL(req.url,origin);
  const p=u.pathname;
  if(req.method==='POST'&&p.startsWith('/v1/connect/')){
   const provider=p.slice('/v1/connect/'.length),c=Object.hasOwn(cfg,provider)?cfg[provider]:null;
   if(provider==='tiktok'||!c?.id||!c?.secret)return json(res,503,{error:'provider not configured'});
   if(sessions.size>=256)return json(res,429,{error:'busy'});
   await body(req);
   if(sessions.size>=256)return json(res,429,{error:'busy'});
   s={provider,handle:random(),start:random(),state:random(),cookie:random(),verifier:random(),deadline:Date.now()+600000,status:'pending',access:null};
   sessions.set(s.handle,s);starts.set(s.start,s);states.set(s.state,s);
   return json(res,200,{session:s.handle,browser:origin.origin+'/authorize/'+s.start,expiresIn:600});
  }
  if(req.method==='GET'&&p.startsWith('/authorize/')){
   s=starts.get(p.slice('/authorize/'.length));
   if(!s||expired(s)||s.status!=='pending')return page(res,false);
   const c=cfg[s.provider],a=new URL(c.auth);
   const q={response_type:'code',redirect_uri:callback(s.provider),scope:c.scope,state:s.state};
   q[s.provider==='tiktok'?'client_key':'client_id']=c.id;
   if(c.pkce){q.code_challenge_method='S256';q.code_challenge=createHash('sha256').update(s.verifier).digest('base64url')}
   a.search=new URLSearchParams(q);
   res.writeHead(302,{Location:a.toString(),'Cache-Control':'no-store','Referrer-Policy':'no-referrer','Set-Cookie':'rek_'+s.state+'='+s.cookie+'; Path=/oauth/callback/'+s.provider+'; Secure; HttpOnly; SameSite=Lax; Max-Age=600'});
   return res.end();
  }
  if(req.method==='GET'&&p.startsWith('/oauth/callback/')){
   const provider=p.slice('/oauth/callback/'.length);
   s=states.get(u.searchParams.get('state'));
   if(!s||s.provider!==provider||s.status!=='pending'||expired(s))return page(res,false);
   const cookie=(req.headers.cookie||'').split(';').map(v=>v.trim()).find(v=>v.startsWith('rek_'+s.state+'='));
   if(cookie!=='rek_'+s.state+'='+s.cookie)return page(res,false);
   states.delete(s.state);starts.delete(s.start);s.status='exchanging';
   const code=u.searchParams.get('code');if(!code||code.length>4096)throw Error('denied');
   const c=cfg[provider],form={client_secret:c.secret,code,grant_type:'authorization_code',redirect_uri:callback(provider)};
   form[provider==='tiktok'?'client_key':'client_id']=c.id;
   if(c.pkce)form.code_verifier=s.verifier;
   const r=await remote(c.token,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams(form)});
   if(typeof r.access_token!=='string'||!r.access_token||!active(s))throw Error('token missing or session closed');
   s.access=r.access_token;
   const account=(await identify(s)).slice(0,80);
   if(!active(s)){s.access=null;return page(res,false)}
   s.account=account;s.status='connected';s.deadline=Math.min(s.deadline,Date.now()+Math.max(1,Number(r.expires_in)||600)*1000);
   return page(res,true);
  }
  const auth=req.headers.authorization||'';
  if(!/^Bearer [A-Za-z0-9_-]{43}$/.test(auth))return json(res,401,{error:'authorization required'});
  s=sessions.get(auth.slice(7));
  if(!s||expired(s))return json(res,401,{error:'expired'});
  if(p==='/v1/session'&&req.method==='GET')return json(res,200,{status:s.status==='exchanging'?'pending':s.status,account:s.status==='connected'?s.account:''});
  if(p==='/v1/session'&&req.method==='DELETE'){remove(s);return json(res,200,{ok:true})}
  if(p==='/v1/prepare'&&req.method==='POST'){
   if(s.status!=='connected'||s.preparing)return json(res,409,{error:'not ready'});
   const data=await body(req);
   if(!active(s)||s.status!=='connected'||s.preparing)return json(res,409,{error:'not ready'});
   s.preparing=true;
   try{
    const target=await prepare(s,data);
    if(!active(s))return json(res,401,{error:'expired'});
    return json(res,200,target);
   }finally{s.preparing=false}
  }
  return json(res,404,{error:'not found'});
 }catch{
  if(s?.status==='exchanging'){s.status='error';s.access=null;return page(res,false)}
  return json(res,502,{error:'request or provider unavailable'});
 }
});
server.requestTimeout=30000;server.headersTimeout=10000;server.maxConnections=64;
server.listen(Number(process.env.PORT||8788),'127.0.0.1');
