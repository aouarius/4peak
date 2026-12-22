// Prüft, dass kein Training verloren geht. Aufruf: node app/src/test-web/speichern.test.js (braucht playwright)
const {chromium}=require("playwright"), assert=require("assert"), path=require("path");
const FILE="file://"+path.resolve(__dirname,"../main/assets/index.html");
const D="2026-12-21", EVE="2026-12-21T18:00:00", SETS={bench:[{w:60,r:8},{w:60,r:8}],row:[{w:50,r:8}]};
(async()=>{
  const b=await chromium.launch(); let failed=0;
  // Android-Brücke nachbauen: merkt sich Aufrufe, saveState/loadState wie die Datei auf dem Handy
  const open=async at=>{const c=await b.newContext({viewport:{width:412,height:915},locale:"de-CH"}), p=await c.newPage(); p.errs=[];
    p.on("pageerror",e=>p.errs.push(e.message)); await p.clock.install({time:new Date(at)});
    await p.addInitScript(()=>{window.__sent=[]; const file=window.name; const real={saveState:j=>{if(window.__noFile) return false; window.name=j; return true},loadState:()=>file||null};
      window.TKNative=new Proxy(real,{get:(t,k)=>t[k]||((...a)=>{window.__sent.push([k,...a])})})});
    await p.goto(FILE); return p};
  const count=(p,d=D)=>p.evaluate(d=>state.done[d]?setCount(state.done[d].sets):null,d);
  const later=async(p,t)=>{await p.clock.setFixedTime(new Date(t)); await p.reload()};
  const test=async(name,at,fn)=>{const p=await open(at); try{await fn(p); assert.deepStrictEqual(p.errs,[]); console.log("ok   "+name)}catch(e){failed++; console.log("FEHL "+name+"\n     "+e.message)} await p.context().close()};

  await test("Beenden vergessen: Sätze werden am nächsten Tag gespeichert",EVE,async p=>{
    await p.evaluate(d=>{startRun(d); rowCheck(0,0); rowCheck(1,0); render()},D); await later(p,"2026-12-22T17:00:00");
    assert.equal(await count(p),2); await p.waitForSelector(".rescue")});
  await test("Uhr nie gespeichert, Handy erst nach Stunden geöffnet",EVE,async p=>{
    const live={date:D,src:"watch",t:Date.parse("2026-12-21T10:00:00"),t0:Date.parse("2026-12-21T09:00:00"),sets:SETS};
    await p.evaluate(x=>onLiveLeftover([x]),live); assert.equal(await count(p),3);
    await p.evaluate(x=>{delete state.done[x.date]; onLiveLeftover([x])},live); assert.equal(await count(p),null,"gelöschtes Training kommt nicht zurück")});
  await test("Verwerfen auf der Uhr löscht die Sätze am Handy nicht",EVE,async p=>{
    await p.evaluate(d=>{startRun(d); rowCheck(0,0); render(); onWatchLive({date:d,t:Date.now()+1,end:true,discard:true})},D);
    assert.equal(await p.evaluate(()=>setCount(runLogs(ui.run))),1)});
  await test("Uhr meldet Ende, ihr Training kommt nie an",EVE,async p=>{
    await p.evaluate(d=>{startRun(d); rowCheck(0,0); render(); onWatchLive({date:d,t:Date.now()+1,end:true})},D); assert.equal(await count(p),1)});
  await test("Altes Ende beendet kein neues Training",EVE,async p=>{
    await p.evaluate(d=>{startRun(d); rowCheck(0,0); render(); onWatchLive({date:d,t:Date.now()-60000,end:true})},D); assert.ok(await p.evaluate(()=>!!ui.run))});
  await test("Übung der Uhr, die der Plan nicht kennt, bleibt erhalten",EVE,async p=>{
    await p.evaluate(d=>{onWatchLive({date:d,t:Date.now(),t0:Date.now()-1e6,sets:{legpress:[{w:100,r:8}]}}); finishRun(); render()},D); assert.equal(await count(p),1)});
  await test("Kürzerer Stand der Uhr überschreibt nichts",EVE,async p=>{
    await p.evaluate(([d,s])=>{state.done[d]={at:"x",rpe:8,sets:s}; onWatchSessions([{date:d,at:"y",sets:{bench:[{w:60,r:8}]}}])},[D,SETS]);
    assert.equal(await count(p),3); assert.equal(await p.evaluate(d=>state.done[d].rpe,D),8)});
  await test("Am Handy entfernte Übung kommt nicht von der Uhr zurück",EVE,async p=>{
    await p.evaluate(d=>{startRun(d); rowCheck(0,0); ui.run.del={1:true}; const id=ui.run.rows[1].id; finishRun(); onWatchSessions([{date:d,at:"y",sets:{[id]:[{w:60,r:8}]}}])},D); assert.equal(await count(p),1)});
  await test("Beenden ohne Häkchen fragt nach",EVE,async p=>{
    await p.evaluate(d=>startRun(d),D); await p.click("[data-finish]"); assert.equal(await count(p),null);
    await p.click('[data-finask="all"]'); assert.ok(await count(p)>10)});
  await test("Speicher voll: Uhr behält ihr Training",EVE,async p=>{
    const r=await p.evaluate(d=>{window.__noFile=true; Storage.prototype.setItem=()=>{throw new Error("Quota")}; return onWatchSessions([{date:d,at:"y",sets:{bench:[{w:60,r:8}]}}])},D);
    assert.equal(r,null); assert.ok(await p.isVisible("#saveerr"))});
  await test("Browser-Speicher leer: Datei der App springt ein",EVE,async p=>{
    await p.evaluate(([d,s])=>{state.done[d]={at:"x",sets:s}; save(); localStorage.clear()},[D,SETS]); await p.reload(); assert.equal(await count(p),3)});
  await test("Über Nacht offen: «heute» stimmt beim Zurückkommen",'2026-12-18T18:00:00',async p=>{
    await p.clock.setFixedTime(new Date(EVE)); await p.evaluate(()=>document.dispatchEvent(new Event("visibilitychange"))); await p.waitForTimeout(400);
    assert.equal(await p.evaluate(()=>todayIso),D)});
  await test("Training aus Bewegungsdaten wiederherstellen",EVE,async p=>{
    const t=Date.parse("2026-12-18T18:00:00"); await p.evaluate(t=>onMotionSets([0,1,2].map(i=>({t:t+i*2e5,ex:"bench",r:8,c:8,w:60}))),t);
    await p.click('[data-rescue="2026-12-18"]'); assert.equal(await count(p,"2026-12-18"),3);
    await p.evaluate(t=>onMotionSets([{t,ex:"bench",r:8,c:8,w:60},{t:t+9e4,ex:"bench",r:8,c:8,w:60}]),t); assert.equal(await p.locator("[data-rescue]").count(),0)});
  await b.close(); console.log(failed?failed+" fehlgeschlagen":"alle bestanden"); process.exit(failed?1:0);
})();
