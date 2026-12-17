import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
export const sleep = ms => new Promise(r=>setTimeout(r,ms));
export class Bidi {
  constructor(url) {
    this.ws = new WebSocket(url);
    this.next = 1;
    this.inflight = new Map();
    this.ready = new Promise((ok,no)=>{
      this.ws.addEventListener("open",ok,{once:true});
      this.ws.addEventListener("error",event=>no(new Error(event.message)),{once:true});
    });
    this.ws.addEventListener("message",e=>{
      const msg=JSON.parse(e.data);
      const handle=this.inflight.get(msg.id);
      if(!handle) return;
      clearTimeout(handle.t);
      this.inflight.delete(msg.id);
      if(msg.type==="error") handle.no(new Error(msg.error+": "+msg.message));
      else handle.ok(msg.result);
    });
  }
  async send(method,params={}) {
    await this.ready;
    const id=this.next++;
    return await new Promise((ok,no)=>{
      const t=setTimeout(()=>{this.inflight.delete(id);no(Error("BiDi deadline "+method));},45000);
      this.inflight.set(id,{ok,no,t});
      this.ws.send(JSON.stringify({id,method,params}));
    });
  }
  async init() {
    await this.send("session.new",{capabilities:{alwaysMatch:{acceptInsecureCerts:false}}});
    this.ctx=(await this.send("browsingContext.getTree")).contexts[0].context;
    return this;
  }
  async target(width,height){
    await this.send("browsingContext.setViewport",{context:this.ctx,viewport:{width,height},devicePixelRatio:1});
  }
  async visit(url) {return this.send("browsingContext.navigate",{context:this.ctx,url,wait:"complete"});}
  async reload() {return this.send("browsingContext.reload",{context:this.ctx,wait:"complete"});}
  async json(expr) {
    const r=await this.send("script.evaluate",{expression:"(async()=>JSON.stringify(await ("+expr+")))()",target:{context:this.ctx},awaitPromise:true});
    if(r.type==="exception") throw new Error("Page assertion: "+r.exceptionDetails.text);
    return JSON.parse(r.result.value);
  }
  async preload(source) {
    return this.send("script.addPreloadScript",{functionDeclaration:source,contexts:[this.ctx]});
  }
  async await(expr, tag, duration=8000) {
    const deadline=Date.now()+duration;
    let v;
    do{
      v=await this.json(expr);
      if(v) return v;
      await sleep(60);
    } while(Date.now()<deadline)
    throw Error("Did not reach "+tag);
  }
  async click(selector) {
    const location=await this.json(`(()=>{const e=document.querySelector(${JSON.stringify(selector)});if(!e||e.disabled)return null;e.scrollIntoView({block:"center"});const b=e.getBoundingClientRect();return [Math.round(b.x+b.width/2),Math.round(b.y+b.height/2)]})()`);
    assert(location,"missing click target "+selector);
    await this.send("input.performActions",{context:this.ctx,actions:[{type:"pointer",id:"mouse",parameters:{pointerType:"mouse"},actions:[
      {type:"pointerMove",x:location[0],y:location[1],duration:20},{type:"pointerDown",button:0},{type:"pointerUp",button:0}
    ]}]});
  }
  async targetText(q,rx) {
    return await this.json(`(()=>[...document.querySelectorAll(${JSON.stringify(q)})].findIndex(x=>x.getBoundingClientRect().width>0&&new RegExp(${JSON.stringify(rx)},"i").test((x.getAttribute("aria-label")||x.textContent).trim())))()`);
  }
  async clickText(q,rx) {
    const index=await this.targetText(q,rx);
    assert(index>=0,"missing visible text "+rx);
    const loc=await this.json(`(()=>{const e=document.querySelectorAll(${JSON.stringify(q)})[${index}];if(e.disabled)return null;e.scrollIntoView({block:"center"});const b=e.getBoundingClientRect();return [Math.round(b.x+b.width/2),Math.round(b.y+b.height/2)]})()`);
    assert(loc,"disabled "+rx);
    await this.send("input.performActions",{context:this.ctx,actions:[{type:"pointer",id:"mouse",parameters:{pointerType:"mouse"},actions:[
      {type:"pointerMove",x:loc[0],y:loc[1],duration:20},{type:"pointerDown",button:0},{type:"pointerUp",button:0}
    ]}]});
  }
  async key(value) {
    await this.send("input.performActions",{context:this.ctx,actions:[{type:"key",id:"kb",actions:[{type:"keyDown",value},{type:"keyUp",value}]}]});
  }
  async fill(selector,value) {
    const expected=await this.json(`(()=>{const e=document.querySelector(${JSON.stringify(selector)});if(!e)return false;e.focus();e.select();return true})()`);
    assert(expected,"missing input "+selector);
    await this.send("input.performActions",{context:this.ctx,actions:[{type:"key",id:"kb",actions:[...value].flatMap(v=>[{type:"keyDown",value:v},{type:"keyUp",value:v}])}]});
  }
  async close() {
    try{await this.send("session.end");}finally{this.ws.close();}
  }
}
export async function connect(profile){
  const cfg=JSON.parse(await readFile(profile+"/WebDriverBiDiServer.json","utf8"));
  assert.equal(cfg.ws_host,"127.0.0.1");
  return await new Bidi("ws://127.0.0.1:"+cfg.ws_port+"/session").init();
}
