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
/* Essen eintragen */
const food=p=>p.evaluate(()=>(state.food[todayIso]||[]).map(x=>[x.n,x.k,x.m,x.g]));
const parse=(p,q)=>p.evaluate(q=>foodParse(q).out.map(o=>o.it?[o.it.n,amtTxt(o.it)]:["?",o.unknown||o.meal.n]),q);
test("Ein Satz wird zu Einträgen, Rückgängig nimmt alle zurück",async p=>{
  await p.click(".plus"); await p.fill("#fq","2 Eier, Brot mit Butter und 3 dl Rivella"); assert.equal(await p.locator(".dish>li").count(),4);
  await p.click("[data-aslot=m]"); assert.equal(await p.inputValue("#fq"),"2 Eier, Brot mit Butter und 3 dl Rivella");
  await p.click("[data-addlog]"); const L=await food(p); assert.deepEqual(L.map(x=>x[0]),["Ei","Vollkornbrot","Butter","Rivella rot"]); assert.ok(L.every(x=>x[2]==="m"&&x[1]>0)); assert.equal(L[0][3],120);
  assert.equal(await p.locator(".sheet").count(),0); await p.click("#toast button"); assert.equal((await food(p)).length,0)});
test("Mengen in Alltagssprache",async p=>{
  assert.deepEqual(await parse(p,"1,5 dl Milch, ein halber Apfel, zwei Scheiben Brot, 3 EL Haferflocken, Skyr 200g, 5 Datteln"),[["Milch 3,5 %","150 ml"],["Apfel","½ Stück"],["Vollkornbrot","2 Scheiben"],["Haferflocken","30 g"],["Skyr natur","200 g"],["Datteln (getrocknet)","40 g"]]);
  assert.deepEqual(await parse(p,"Spaghetti mit Tomatensauce"),[["Spaghetti mit Tomatensauce","400 g"]]);
  assert.deepEqual(await parse(p,"Poulet mit Reis"),[["Hähnchenbrust","150 g"],["Reis","200 g"]]);
  assert.equal((await parse(p,"Zmorge Kaffee mit Milch"))[1][1],"30 ml"); assert.deepEqual(await parse(p,"Xyzabc"),[["?","Xyzabc"]])});
test("Unbekanntes lässt sich ohne KI mit einer Portionsgrösse eintragen",async p=>{
  await p.click(".plus"); await p.fill("#fq","Grossmutters Eintopf"); assert.equal(await p.locator("[data-addlog]").count(),0); await p.click('[data-unk="m"]'); await p.click("[data-addlog]");
  const [n,k]=(await food(p))[0]; assert.ok(/Eintopf/.test(n)&&k>100)});
test("Portion ändern mit + und −, auch nachträglich",async p=>{
  await p.click(".plus"); await p.fill("#fq","Banane"); await p.click('[data-pstep="1"]'); await p.click("[data-addlog]"); assert.equal((await food(p))[0][3],180);
  await p.evaluate(()=>go("ernaehrung")); await p.click("[data-fedit]"); await p.click('[data-fstep="-1"]'); assert.deepEqual((await food(p))[0].slice(1),[108,(await food(p))[0][2],120]);
  await p.click("[data-fdel]"); assert.equal((await food(p)).length,0); await p.click("#toast button"); assert.equal((await food(p)).length,1)});
test("Wie meistens: ein Tipp trägt die übliche Mahlzeit ein",async p=>{
  await p.evaluate(()=>{for(const i of [1,2,3]) state.food[dayAdd(todayIso,-i)]=[{n:"Skyr",k:120,p:16,m:"f"},{n:"Banane",k:108,p:1,m:"f"}]; state.food[dayAdd(todayIso,-4)]=[{n:"Müsli",k:300,p:9,m:"f"}]; go("ernaehrung")});
  await p.click('.ghostrow[data-usual="f"]'); assert.deepEqual((await food(p)).map(x=>[x[0],x[1],x[2]]),[["Skyr",120,"f"],["Banane",108,"f"]]);
  await p.click('[data-mealsave="f"]'); await p.click(".plus"); await p.click("[data-addmeal]"); assert.equal((await food(p)).length,4)});
test("Grob schätzen braucht zwei Tipps",async p=>{await p.click(".plus"); await p.click('[data-amode="rough"]'); await p.click('[data-rough="l"]'); const L=await p.evaluate(()=>state.food[todayIso]); assert.ok(L[0].est&&L[0].k>200)});
test("Alte Einträge ohne Mahlzeit bleiben sichtbar und lassen sich ändern",async p=>{
  await p.evaluate(()=>{state.food[todayIso]=[{n:"Reis, 200 g",k:260,p:5},{n:"Döner",k:700,p:35}]; go("ernaehrung")}); assert.equal(await p.locator(".fent").count(),2);
  await p.click('[data-fedit="0"]'); await p.click('[data-fstep="1"]'); const [n,k,,g]=(await food(p))[0]; assert.deepEqual([n,k,g],["Reis",293,225])});
test("Antwort aus der Benachrichtigung landet einmal im Tagebuch",async p=>{
  const d=await p.evaluate(()=>todayIso);
  await p.addInitScript(d=>{window.TKNative=new Proxy({foodInbox:()=>JSON.stringify([{id:"a1",d,h:12.75,txt:"Poulet mit Reis"}]),foodInboxDone:x=>{window.__done=x}},{get:(o,k)=>o[k]||(()=>null)})},d);
  await p.reload(); await p.evaluate(()=>onFoodInbox());
  const L=await food(p); assert.equal(L.length,2); assert.equal(L[0][2],"m"); assert.equal(await p.evaluate(()=>window.__done),'["a1"]')});
test("Anderer Tag steht direkt unter der Woche",async p=>{await p.evaluate(()=>go("kalender"));
  await p.evaluate(()=>{const b=[...document.querySelectorAll(".pk")].find(x=>x.dataset.day!==todayIso); b.click()});
  assert.ok(await p.evaluate(()=>!!document.querySelector(".week").nextElementSibling.querySelector("[data-day]")))});

test("Satz-Coach schlägt nach einem zu schweren Satz weniger vor",async p=>{await start(p);
  const v=await p.evaluate(()=>[setAdvice(60,8,0,"6–10",2.5),setAdvice(60,4,0,"6–10",2.5).w,setAdvice(60,7,60,"6–10",2.5).w,setAdvice(60,13,0,"6–10",2.5).w]); assert.deepEqual(v,[null,55,57.5,65]);
  await p.evaluate(()=>{ui.run.rows[0].sets.forEach(y=>y.r=3); render()}); await p.click(".dock [data-rdone]"); await p.click("[data-advice]");
  const y=await row(p,0,1); assert.ok(y.w<50&&y.r>=6); assert.equal(await p.locator("[data-advice]").count(),0)});
test("Gerät besetzt: später machen oder heute ersetzen",async p=>{await start(p);
  await p.click("[data-busyask]"); await p.click('[data-busy="later"]'); assert.equal(await p.evaluate(()=>curEx(ui.run,runSession(ui.run))),1);
  await p.click("[data-busyask]"); const alt=await p.evaluate(()=>{const b=[...document.querySelectorAll("[data-busy]")].find(x=>EX[x.dataset.busy]); b.click(); return b.dataset.busy});
  assert.equal(await p.evaluate(()=>runSession(ui.run).items[curEx(ui.run,runSession(ui.run))].id),alt);
  await p.click(".dock [data-rdone]"); assert.equal(await p.evaluate(id=>runLogs(ui.run)[id].filter(y=>y.t!=="w").length,alt),1); assert.equal(await p.evaluate(()=>(state.block||[]).length),0)});
test("Weniger Zeit kürzt nur dieses Training",async p=>{
  const r=await p.evaluate(()=>{const f=m=>{state.short=m?{[todayIso]:m}:{}; return sessMin(sessionFor(todayIso))}; const o=[f(0),f(45),f(30),f(20)]; const next=nextTrainingDate(); state.short={[todayIso]:20}; const other=[...Array(9)].map((_,i)=>iso(new Date(2026,11,22+i))).find(d=>sessionFor(d)); return [o,sessMin(sessionFor(other))]});
  assert.ok(r[0][1]<=45&&r[0][2]<=30&&r[0][3]<=20,JSON.stringify(r)); assert.ok(r[1]>=r[0][1])});
test("Nach drei Wochen Pause leichter einsteigen",async p=>{
  const r=await p.evaluate(()=>{const s=sessionFor(todayIso), id=s.items[0].id; const w=d=>{state.done={[d]:{sets:{[id]:[{w:100,r:8},{w:100,r:8}]}}}; return suggestion(s.items[0],todayIso).w}; return [w("2026-12-14"),w("2026-11-30")]});
  assert.equal(r[0],100); assert.equal(r[1],90)});

(async()=>{const b=await chromium.launch(); let bad=0;
  await Promise.all(T.map(async([n,f])=>{const c=await b.newContext({viewport:{width:412,height:915}}), p=await c.newPage(), errs=[]; p.on("pageerror",e=>errs.push(e.message)); p.setDefaultTimeout(8000);
    // Fester Trainingstag (Montag), damit immer eine Einheit ansteht
    await p.clock.install({time:new Date("2026-12-21T18:00:00")});
    try{await p.goto(URL); await p.evaluate(()=>{state.profile.example=false; state.coach.on=false; save(); render()}); await f(p); assert.deepEqual(errs,[]); console.log("ok   "+n)}catch(e){bad++; console.log("FEHLER "+n+"\n  "+String(e.message).slice(0,400))} await c.close()}));
  await b.close(); console.log(bad?bad+" fehlgeschlagen":"alle bestanden"); process.exit(bad?1:0)})();
