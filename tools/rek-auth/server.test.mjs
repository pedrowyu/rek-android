import { test } from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createHash } from 'node:crypto';

test('OAuth browser binding, one-use callback, isolated session and duplicate preparation',async(t)=>{
  // All provider traffic is simulated; no credentials or real live events.
  process.env.REK_AUTH_BASE_URL='https://rek.example';
  process.env.GOOGLE_CLIENT_ID='fake-client';
  process.env.GOOGLE_CLIENT_SECRET='fake-secret';
  const network=globalThis.fetch;
  let challenge='',exchanges=0,streams=0,broadcasts=0,binds=0;
  const reply=(data)=>new Response(JSON.stringify(data),{status:200,headers:{'content-type':'application/json'}});
  globalThis.fetch=async(url,opts={})=>{
    const u=new URL(url);
    if(u.origin==='https://oauth2.googleapis.com'){
      exchanges++;
      assert.equal(u.pathname,'/token');
      const body=new URLSearchParams(opts.body);
      assert.equal(body.get('client_id'),'fake-client');
      assert.equal(body.get('client_secret'),'fake-secret');
      assert.equal(body.get('code'),'mock-code');
      assert.equal(body.get('redirect_uri'),'https://rek.example/oauth/callback/youtube');
      assert.equal(createHash('sha256').update(body.get('code_verifier')).digest('base64url'),challenge);
      return reply({access_token:'mock-access',expires_in:600});
    }
    assert.equal(u.origin,'https://youtube.googleapis.com');
    assert.equal(opts.headers.Authorization,'Bearer mock-access');
    if(u.pathname==='/youtube/v3/channels')return reply({items:[{id:'channel-1',snippet:{title:'Test channel'}}]});
    if(u.pathname==='/youtube/v3/liveStreams'){
      streams++;
      return reply({id:'stream-1',cdn:{ingestionInfo:{rtmpsIngestionAddress:'rtmps://example.com/live',streamName:'mock-key'}}});
    }
    if(u.pathname==='/youtube/v3/liveBroadcasts'){
      broadcasts++;
      const data=JSON.parse(opts.body);
      assert.equal(data.status.privacyStatus,'private');
      assert.equal(data.status.selfDeclaredMadeForKids,false);
      return reply({id:'broadcast-1'});
    }
    if(u.pathname==='/youtube/v3/liveBroadcasts/bind'){
      binds++;
      assert.equal(u.searchParams.get('streamId'),'stream-1');
      return reply({id:'broadcast-1'});
    }
    throw Error('Unexpected provider request: '+u.pathname);
  };
  t.after(()=>{globalThis.fetch=network});
  const {server}=await import('./server.mjs');
  server.listen(0,'127.0.0.1');await once(server,'listening');
  t.after(()=>{server.closeAllConnections();return new Promise(resolve=>server.close(resolve));});
  const base='http://127.0.0.1:'+server.address().port;
  const call=(path,opts={})=>network(base+path,{redirect:'manual',...opts});
  const post=(path,data,session)=>call(path,{method:'POST',headers:{'content-type':'application/json',...(session?{authorization:'Bearer '+session}:{})},body:JSON.stringify(data)});
  assert.equal((await post('/v1/connect/tiktok',{})).status,503);
  assert.equal((await post('/v1/connect/unknown',{})).status,503);
  assert.equal((await call('/v1/session')).status,401);
  const connect=await post('/v1/connect/youtube',{});
  assert.equal(connect.status,200);
  assert.equal(connect.headers.get('cache-control'),'no-store');
  const {session,browser}=await connect.json();
  assert.match(session,/^[A-Za-z0-9_-]{43}$/);
  const auth={authorization:'Bearer '+session};
  const sessionStatus=()=>call('/v1/session',{headers:auth});
  assert.deepEqual(await (await sessionStatus()).json(),{status:'pending',account:''});
  assert.equal((await post('/v1/prepare',{title:'Test'},session)).status,409);
  const start=await call(new URL(browser).pathname);
  assert.equal(start.status,302);
  const url=new URL(start.headers.get('location'));
  assert.equal(url.origin,'https://accounts.google.com');
  assert.equal(url.searchParams.get('code_challenge_method'),'S256');
  challenge=url.searchParams.get('code_challenge');
  const state=url.searchParams.get('state');
  const setCookie=start.headers.get('set-cookie');
  assert.match(setCookie,/Secure; HttpOnly; SameSite=Lax/);
  const cookie=setCookie.split(';')[0];
  const callback='/oauth/callback/youtube?'+new URLSearchParams({state,code:'mock-code'});
  assert.equal((await call(callback)).status,400);
  assert.equal((await call(callback.replace('/youtube?','/kick?'),{headers:{cookie}})).status,400);
  assert.equal(exchanges,0);
  assert.equal((await call(callback,{headers:{cookie}})).status,200);
  assert.equal((await call(callback,{headers:{cookie}})).status,400);
  assert.equal(exchanges,1);
  assert.deepEqual(await (await sessionStatus()).json(),{status:'connected',account:'Test channel'});
  const data={title:'Private test',privacy:'private',madeForKids:false,resolution:720};
  const prepared=await post('/v1/prepare',data,session);
  assert.equal(prepared.status,200);
  const destination={endpoint:'rtmps://example.com/live',key:'mock-key'};
  assert.deepEqual(await prepared.json(),destination);
  assert.deepEqual(await (await post('/v1/prepare',data,session)).json(),destination);
  assert.deepEqual([streams,broadcasts,binds],[1,1,1]);
  assert.equal((await call('/v1/session',{method:'DELETE',headers:auth})).status,200);
  assert.equal((await sessionStatus()).status,401);
  assert.equal((await post('/v1/prepare',data,session)).status,401);
});
