const EQL=['31','50','80','125','200','315','500','800','1.25k','2k','3.15k','5k','8k','12.5k','16k'];
const CUT32=[28,35,44,55,69,86,108,135,170,212,266,333,417,522,654,819,1025,1284,1608,2013,2521,3157,3953,4950,6199,7762,9720,12171,15241,17500,19000,20000];
const CTR32=CUT32.map((c,i)=>Math.sqrt((i?CUT32[i-1]:20)*c));
const EQM=[
  [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],[8,10,8,5,2,0,0,0,0,0,1,2,3,2,1],
  [-4,-3,-2,0,2,4,5,6,6,5,4,2,0,-1,-2],[4,5,4,2,0,-1,0,2,3,4,4,5,6,5,4],
  [10,12,9,4,0,-2,-3,-2,0,2,4,6,8,7,5],[6,5,3,1,-2,-3,-1,2,4,5,6,5,4,3,2],
  [2,3,3,2,1,0,1,2,3,4,3,4,5,4,3],[-8,-6,-4,-1,1,2,2,2,1,0,-1,-2,-3,-4,-5]
];
let S={}, dragPad=false, curTab=0, aeqLoaded=false;

eqList.innerHTML = EQL.map((lb,i)=>`<div class="eqR"><div class="eqF">${lb}</div><button class="b sb" onclick="nEq(${i},-1)">−</button><input type="range" id="eq${i}" min="-24" max="24" step="1" value="0" oninput="sEq(${i},+this.value)"><button class="b sb" onclick="nEq(${i},1)">+</button><div class="eqV" id="ev${i}">0.0</div></div>`).join('');

const s2f=v=>Math.round(20*Math.pow(900,v/1000)/5)*5;
const f2s=f=>Math.round(1000*Math.log(Math.max(20,Math.min(18000,f))/20)/Math.log(900));
const fmtHz=f=>f>=1000?(f/1000).toFixed(1)+'kHz':f+'Hz';
const esc=s=>String(s).replace(/[&<>"']/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m]));

function goTab(i){
  curTab=i;
  for(let k=0;k<5;k++){
    document.getElementById('tab'+k).className='tab'+(k===i?' act':'');
    document.getElementById('n'+k).className='nb'+(k===i?' act':'');
  }
  drawAllGraphs();
}

function drawPad(){
  const cv=pad, x=cv.getContext('2d'), W=cv.width, cx=W/2, cy=W/2, R=cx-18;
  x.clearRect(0,0,W,W);
  let g=x.createRadialGradient(cx,cy,8,cx,cy,R);
  g.addColorStop(0,'#1b2538'); g.addColorStop(1,'#0c1018');
  x.fillStyle=g; x.beginPath(); x.arc(cx,cy,R,0,2*Math.PI); x.fill();
  x.strokeStyle='#2a354d'; x.lineWidth=1;
  [0.33,0.66,1].forEach(k=>{x.beginPath();x.arc(cx,cy,R*k,0,2*Math.PI);x.stroke()});
  x.beginPath(); x.moveTo(cx-R,cy); x.lineTo(cx+R,cy); x.moveTo(cx,cy-R); x.lineTo(cx,cy+R); x.stroke();
  x.font='bold 10px sans-serif'; x.textAlign='center';
  x.fillStyle='#00e699'; x.fillText('SÔI ĐỘNG',cx,24);
  x.fillStyle='#a88bff'; x.fillText('DỊU ÊM',cx,W-16);
  x.textAlign='left'; x.fillStyle='#ff9e4a'; x.fillText('ẤM',16,cy+4);
  x.textAlign='right'; x.fillStyle='#5bc8ff'; x.fillText('SÁNG',W-16,cy+4);

  let bx=S.bx||0, by=S.by||0;
  let px=cx+(bx/100)*R, py=cy-(by/100)*R;
  let col=bx<-15?'255,158,74':(bx>15?'91,200,255':(by<-15?'168,139,255':'0,230,153'));
  let grd=x.createRadialGradient(px,py,3,px,py,34);
  grd.addColorStop(0,`rgba(${col},0.75)`); grd.addColorStop(1,`rgba(${col},0)`);
  x.fillStyle=grd; x.beginPath(); x.arc(px,py,34,0,2*Math.PI); x.fill();
  x.fillStyle=`rgb(${col})`; x.strokeStyle='#fff'; x.lineWidth=2.5;
  x.beginPath(); x.arc(px,py,10,0,2*Math.PI); x.fill(); x.stroke();
  let t1=bx<-10?'Ấm '+(-bx)+'%':(bx>10?'Sáng '+bx+'%':'Cân bằng');
  let t2=by>10?'Sôi động '+by+'%':(by<-10?'Dịu êm '+(-by)+'%':'Phẳng');
  bsT.innerText=t1+' • '+t2;
}
function padMove(e){
  const r=pad.getBoundingClientRect(), cx=r.width/2, cy=r.height/2, R=cx-18;
  let nx=(e.clientX-r.left-cx)/R, ny=-(e.clientY-r.top-cy)/R;
  let d=Math.hypot(nx,ny); if(d>1){nx/=d; ny/=d}
  DspV2.setParam('bx',String(Math.round(nx*100)));
  DspV2.setParam('by',String(Math.round(ny*100)));
  sync();
}
pad.onpointerdown=e=>{dragPad=true; pad.setPointerCapture(e.pointerId); padMove(e)};
pad.onpointermove=e=>{if(dragPad)padMove(e)};
pad.onpointerup=()=>{dragPad=false};
function rstBs(){DspV2.setParam('bx','0'); DspV2.setParam('by','0'); sync()}

function drawGrid(x,W,H){
  const xf=f=>W*Math.log10(f/20)/3, yd=d=>H*(18-d)/54;
  x.strokeStyle='#1d2535'; x.lineWidth=1; x.fillStyle='#596882'; x.font='10px sans-serif';
  [30,60,100,200,500,1000,2000,5000,10000].forEach(f=>{let p=xf(f);x.beginPath();x.moveTo(p,0);x.lineTo(p,H);x.stroke();x.fillText(f>=1e3?(f/1e3)+'k':f,p+2,H-3)});
  [12,0,-12,-24].forEach(d=>{let p=yd(d);x.strokeStyle=d===0?'#324059':'#19202e';x.beginPath();x.moveTo(0,p);x.lineTo(W,p);x.stroke();x.fillText((d>0?'+':'')+d,2,p-2)});
  return {xf,yd};
}

function drawGraph(cv){
  if(!cv||!S.curveL)return;
  const x=cv.getContext('2d'), W=cv.width, H=cv.height;
  x.clearRect(0,0,W,H);
  const {xf,yd}=drawGrid(x,W,H);
  function plot(arr,col){
    x.strokeStyle=col; x.lineWidth=2.3; x.beginPath();
    for(let i=0;i<arr.length;i++){
      let px=xf(CTR32[i]), py=yd(Math.max(-36,Math.min(18,arr[i])));
      i?x.lineTo(px,py):x.moveTo(px,py);
    }
    x.stroke();
  }
  let sameLR=S.chMode===0 && !S.muteL && !S.muteR && S.curveL.every((v,i)=>Math.abs(v-S.curveR[i])<0.25);
  if(sameLR) plot(S.curveL,'#00e699');
  else{
    if(!S.muteL && (S.chMode===0 || S.roleL!==5)) plot(S.curveL,'#ff8c2b');
    if(!S.muteR && (S.chMode===0 || S.roleR!==5)) plot(S.curveR,'#29b6f6');
  }
}

function drawCalGraph(){
  const cv=grCal; if(!cv)return;
  const x=cv.getContext('2d'), W=cv.width, H=cv.height;
  x.clearRect(0,0,W,H);
  const {xf,yd}=drawGrid(x,W,H);
  if(!S.hasMeas){
    x.fillStyle='#6d7b94'; x.font='12px sans-serif'; x.textAlign='center';
    x.fillText('Chưa có dữ liệu đo — Chọn loại loa rồi bấm Bắt đầu đo',W/2,H/2);
    x.textAlign='left'; return;
  }
  function plot(arr,col,lw){
    x.strokeStyle=col; x.lineWidth=lw; x.beginPath();
    for(let i=0;i<arr.length;i++){
      let px=xf(CTR32[i]), py=yd(Math.max(-36,Math.min(18,arr[i])));
      i?x.lineTo(px,py):x.moveTo(px,py);
    }
    x.stroke();
  }
  if(S.measAvg) plot(S.measAvg,'#ffd54f',1.8);
  if(S.calAfter && S.calOn) plot(S.calAfter,'#00e699',2.4);
}
function drawAllGraphs(){ drawGraph(grEq); drawGraph(grXo); drawCalGraph(); }

function rnd(){
  devT.innerText=S.devName||'Trọng Dsp V2';
  stT.innerText=S.status||''; stT.style.color=S.bypass?'#ff7a87':'#00e699';
  bByp.className='b'+(S.bypass?' r':' on'); bByp.innerText=S.bypass?'ĐANG TẮT':'DSP BẬT';
  for(let i=0;i<6;i++) document.getElementById('p'+i).className='b'+(S.p===i?' on':'');

  bAv.className='b'+(S.activeVol?' on':''); bAv.innerText=S.activeVol?'BẬT':'TẮT';
  vCur.innerText=(S.volPct||0)+'%'; activeStr.value=S.activeStr; avT.innerText=S.activeStr+'%';
  punch.value=S.punch; pnT.innerText=S.punch+'%';
  bVoc.className='b'+(S.vocal?' on':''); bVoc.innerText=S.vocal?'BẬT':'TẮT';

  pre.value=S.pre; prT.innerText=(S.pre>0?'+':'')+S.pre+' dB';
  for(let i=0;i<15;i++){let v=S.eq[i]*0.5; document.getElementById('eq'+i).value=S.eq[i]; document.getElementById('ev'+i).innerText=(v>0?'+':'')+v.toFixed(1)}
  bAeq.className='b'+(S.autoEqOn?' on':''); bAeq.innerText=S.autoEqOn?'BẬT':'TẮT';
  aeqCnt.innerText=(S.autoEqCnt||0)+' lọc';
  if(!aeqLoaded){aeqIn.value=S.autoEqText||''; aeqLoaded=true}

  cm0.className='b'+(S.chMode===0?' on':''); cm1.className='b'+(S.chMode===1?' on':'');
  xoQuick.style.display=S.chMode===1?'grid':'none';
  xoLOnly.style.display=S.chMode===1?'block':'none';
  xoROnly.style.display=S.chMode===1?'block':'none';

  roleL.value=S.roleL; roleR.value=S.roleR;
  hpLB.style.display=(S.roleL>=1&&S.roleL<=4)?'block':'none';
  lpLB.style.display=(S.roleL>=1&&S.roleL<=4)?'block':'none';
  hpRB.style.display=(S.roleR>=1&&S.roleR<=4)?'block':'none';
  lpRB.style.display=(S.roleR>=1&&S.roleR<=4)?'block':'none';
  hpL.value=f2s(S.hpL); hpLT.innerText=S.hpL<=20?'Tắt':fmtHz(S.hpL);
  lpL.value=f2s(S.lpL); lpLT.innerText=S.lpL>=18000?'Tắt':fmtHz(S.lpL);
  hpR.value=f2s(S.hpR); hpRT.innerText=S.hpR<=20?'Tắt':fmtHz(S.hpR);
  lpR.value=f2s(S.lpR); lpRT.innerText=S.lpR>=18000?'Tắt':fmtHz(S.lpR);
  slpLB.innerText=S.slpL+'dB'; slpRB.innerText=S.slpR+'dB';
  gainL.value=S.gainL; gLT.innerText=(S.gainL>0?'+':'')+S.gainL+' dB';
  gainR.value=S.gainR; gRT.innerText=(S.gainR>0?'+':'')+S.gainR+' dB';
  mL.className='b'+(S.muteL?' r':' on'); mL.innerText=S.muteL?'TẮT':'BẬT';
  mR.className='b'+(S.muteR?' r':' on'); mR.innerText=S.muteR?'TẮT':'BẬT';
  sL.className='b'+(!S.muteL&&S.muteR?' or':''); sR.className='b'+(S.muteL&&!S.muteR?' bl':'');

  bCalOn.className='b'+(S.calOn&&S.hasMeas?' on':''); bCalOn.innerText=S.calOn&&S.hasMeas?'ĐANG BẬT':'TẮT';
  calPlay.value=S.calPlay; calSpk.value=S.calSpk; calBox.value=S.calBox;
  calSize.value=S.calSize; calAmp.value=S.calAmp;
  fbBox.style.display=(S.calBox===1||S.calBox===2)?'block':'none';
  calFb.value=S.calFb; fbT.innerText=S.calFb===0?'Tự động':S.calFb+'Hz';
  bCalRun.className='b'+(S.calBusy?' r':' on');
  bCalRun.innerText=S.calBusy?'⏹ Dừng đo':'🎙 Bắt đầu đo (Vẫy chậm ĐT)';
  calBar.style.width=(S.calProg||0)+'%';
  calMsg.innerText=S.calMsg||'';
  for(let i=0;i<5;i++) document.getElementById('ct'+i).className='b'+(S.calTaste===i?' on':'');

  bMbc.className='b'+(S.mbcOn?' on':''); bMbc.innerText=S.mbcOn?'BẬT':'TẮT';
  mbcSub.value=S.mbcSub; msT.innerText=S.mbcSub+'%';
  mbcBass.value=S.mbcBass; mbT.innerText=S.mbcBass+'%';
  mbcMid.value=S.mbcMid; mmT.innerText=S.mbcMid+'%';
  mbcHigh.value=S.mbcHigh; mhT.innerText=S.mbcHigh+'%';
  bLim.className='b'+(S.limOn?' on':''); bLim.innerText=S.limOn?'BẬT':'TẮT';
  limThr.value=S.limThr; ltT.innerText=S.limThr+' dB';
  limRel.value=S.limRel; lrT.innerText=S.limRel+' ms';
  bal.value=S.bal; blT.innerText=S.bal===0?'Giữa':(S.bal<0?'Trái '+(-S.bal):'Phải '+S.bal);

  for(let i=0;i<4;i++) document.getElementById('tm'+i).className='b'+(S.testMode===i?' on':'');
  for(let i=0;i<3;i++) document.getElementById('tc'+i).className='b'+(S.testCh===i?' on':'');
  tfBox.style.display=S.testMode===1?'block':'none';
  testFreq.value=f2s(S.testFreq); tfT.innerText=fmtHz(S.testFreq);

  bAp.className='b'+(S.autoProf?' on':''); bAp.innerText=S.autoProf?'BẬT':'TẮT';
  devCur.innerText=S.devName||'--'; pCurN.innerText=(S.p||0)+1;
  am0.className='b'+(S.attachMode===0?' on':''); am1.className='b'+(S.attachMode===1?' on':'');
  devList.innerHTML=(S.devs&&S.devs.length)?S.devs.map(d=>`<div class="dRow"><div><b>${esc(d.n)}</b><div style="color:#00e699">Tự mở: Preset P${d.p+1}</div></div><button class="b r" onclick="delDev('${esc(d.k)}')">Xóa</button></div>`).join(''):'<div style="font-size:11px;color:#6d7b94;text-align:center;padding:8px">Chưa gắn thiết bị nào</div>';

  drawPad(); drawAllGraphs();
}

function sync(){try{S=JSON.parse(DspV2.getState()); rnd()}catch(e){}}
function sV(k,v){DspV2.setParam(k,String(v)); sync()}
function nV(k,d,mn,mx){sV(k,Math.max(mn,Math.min(mx,(S[k]||0)+d)))}
function tog(k){sV(k,S[k]?0:1)}
function sEq(i,v){DspV2.setParam('eq'+i,String(v)); sync()}
function nEq(i,d){sEq(i,Math.max(-24,Math.min(24,(S.eq[i]||0)+d)))}
function eqM(m){DspV2.setParam('eqall',EQM[m].join(',')); sync()}
function applyAeq(){DspV2.setParam('autoEqText',aeqIn.value); DspV2.setParam('autoEqOn','1'); sync(); alert('Đã áp dụng AutoEQ!')}
function clearAeq(){aeqIn.value=''; DspV2.setParam('autoEqText',''); DspV2.setParam('autoEqOn','0'); sync()}
function doSwap(){DspV2.swapLR(); sync()}
function unmuteAll(){DspV2.setParam('muteL','0'); DspV2.setParam('muteR','0'); sync()}
function solo(ch){
  if(ch===0){let on=(!S.muteL&&S.muteR); DspV2.setParam('muteL','0'); DspV2.setParam('muteR',on?'0':'1')}
  else{let on=(S.muteL&&!S.muteR); DspV2.setParam('muteR','0'); DspV2.setParam('muteL',on?'0':'1')}
  sync();
}
function q2w(type){
  DspV2.setParam('chMode','1'); DspV2.setParam('muteL','0'); DspV2.setParam('muteR','0');
  if(type===1){
    DspV2.setParam('roleL','1'); DspV2.setParam('hpL','40'); DspV2.setParam('lpL','150');
    DspV2.setParam('roleR','3'); DspV2.setParam('hpR','150'); DspV2.setParam('lpR','18000');
  } else {
    DspV2.setParam('roleL','2'); DspV2.setParam('hpL','45'); DspV2.setParam('lpL','2500');
    DspV2.setParam('roleR','4'); DspV2.setParam('hpR','2500'); DspV2.setParam('lpR','18000');
  }
  sync();
}
function runCalBtn(){
  if(S.calBusy) DspV2.stopCal();
  else DspV2.startCal();
  setTimeout(sync,150);
}
function clrCal(){DspV2.clearCal(); sync()}
function ldP(i){aeqLoaded=false; DspV2.loadP(i); sync()}
function svP(){DspV2.saveP(S.p); alert('Đã lưu Preset P'+(S.p+1))}
function bindDev(){DspV2.bindDev(S.p); sync(); alert('Đã gắn Preset P'+(S.p+1)+' cho '+S.devName)}
function delDev(k){DspV2.unbindDev(k); sync()}

sync();
setInterval(()=>{
  let tag=document.activeElement?document.activeElement.tagName:'';
  if(!dragPad && tag!=='SELECT' && tag!=='TEXTAREA') sync();
},500);
