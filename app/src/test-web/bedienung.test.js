/* Bedienung im Browser prüfen: Bedienleiste im Training, Rückgängig, schnelles Eintragen.
   Aufruf: node app/src/test-web/bedienung.test.js */
const assert=require("node:assert"), path=require("node:path"), {chromium}=require("playwright");
const URL="file://"+path.resolve(__dirname,"../main/assets/index.html");
const T=[]; const test=(n,f)=>T.push([n,f]);
const row=(p,i,k)=>p.evaluate(([i,k])=>ui.run.rows[i].sets[k],[i,k]);
const start=async p=>{await p.evaluate(()=>{startRun(todayIso); ui.run.warm.done=true; for(const r of Object.values(ui.run.rows)) r.sets=r.sets.filter(y=>y.t!=="w").map(y=>Object.assign(y,{w:50,r:8,done:false})); render()})};

test("− und + ändern den aktuellen Satz und die folgenden Gewichte",async p=>{await start(p);
  const w=(await row(p,0,0)).w; await p.click('[data-dk="w:1"]'); await p.click('[data-dk="r:-1"]');
  const a=await row(p,0,0), b=await row(p,0,1); assert.ok(a.w>w); assert.equal(a.r,7); assert.equal(b.w,a.w); assert.equal(b.r,8)});
test("Gedrückt halten zählt weiter und hört beim Loslassen auf",async p=>{await start(p);
  const b=await p.locator('[data-dk="r:1"]').boundingBox(); await p.mouse.move(b.x+10,b.y+10); await p.mouse.down(); await p.waitForTimeout(1000); await p.mouse.up();
  const r=(await row(p,0,0)).r; assert.ok(r>=11,"nur "+r); await p.waitForTimeout(300); assert.equal((await row(p,0,0)).r,r);
  await p.click('[data-dk="r:1"]'); assert.equal((await row(p,0,0)).r,r+1)});
test("Tipp auf die Zahl öffnet das Eingabefeld",async p=>{await start(p);
  await p.click('[data-dktype="w"]'); assert.equal(await p.evaluate(()=>document.activeElement.dataset.rv),"0:0:w")});
test("Gespeicherter Satz lässt sich zurücknehmen",async p=>{await start(p);
  await p.click(".dock [data-rdone]"); assert.equal((await row(p,0,0)).done,true); await p.click("[data-dkundo]"); assert.equal((await row(p,0,0)).done,false); assert.equal(await p.evaluate(()=>ui.run.restUntil),null)});
test("Ganzes Training nur über die Bedienleiste, danach Anstrengung",async p=>{await start(p);
  for(let i=0;i<60&&!await p.locator(".dock [data-finish]").count();i++) await p.evaluate(()=>document.querySelector(".dock [data-rdone]").click());
  await p.click(".dock [data-finish]"); await p.click('[data-rpe="9"]'); assert.equal(await p.evaluate(()=>state.done[todayIso].rpe),9);
  await p.click("[data-closesum]"); assert.equal(await p.evaluate(()=>ui.tab),"kalender")});
test("Training verkleinern und fortsetzen",async p=>{await start(p); await p.click("[data-runmin]"); assert.ok(await p.isVisible(".bnav")); await p.click(".hero .go"); assert.ok(await p.isVisible(".dock"))});
test("Oft gegessen: ein Tipp trägt ein, Rückgängig nimmt es weg",async p=>{
  await p.evaluate(()=>{state.food[todayIso]=[{n:"Skyr",k:120,p:16}]; go("ernaehrung")}); const n=()=>p.evaluate(()=>state.food[todayIso].length);
  await p.click("[data-fagain]"); assert.equal(await n(),2); await p.click("#toast button"); assert.equal(await n(),1);
  await p.click("[data-fdel]"); assert.equal(await n(),0); await p.click("#toast button"); assert.equal(await n(),1)});
test("Anderer Tag steht direkt unter der Woche",async p=>{await p.evaluate(()=>go("kalender"));
  await p.evaluate(()=>{const b=[...document.querySelectorAll(".wday")].find(x=>x.dataset.day!==todayIso); b.click()});
  assert.ok(await p.evaluate(()=>!!document.querySelector(".week").nextElementSibling.querySelector("[data-day]")))});

(async()=>{const b=await chromium.launch(); let bad=0;
  await Promise.all(T.map(async([n,f])=>{const c=await b.newContext({viewport:{width:412,height:915}}), p=await c.newPage(), errs=[]; p.on("pageerror",e=>errs.push(e.message)); p.setDefaultTimeout(8000);
    // Fester Trainingstag (Montag), damit immer eine Einheit ansteht
    await p.clock.install({time:new Date("2026-12-21T18:00:00")});
    try{await p.goto(URL); await p.evaluate(()=>{state.profile.example=false; state.coach.on=false; save(); render()}); await f(p); assert.deepEqual(errs,[]); console.log("ok   "+n)}catch(e){bad++; console.log("FEHLER "+n+"\n  "+String(e.message).slice(0,400))} await c.close()}));
  await b.close(); console.log(bad?bad+" fehlgeschlagen":"alle bestanden"); process.exit(bad?1:0)})();
