'use strict';
const $=id=>document.getElementById(id);
const text=(id,msg)=>{$(id).textContent=msg};
const show=(id,v)=>{$(id).hidden=!v};
const el=(tag,msg,cls)=>{
  const item=document.createElement(tag);
  if(msg!=null)item.textContent=msg;
  if(cls)item.className=cls;
  return item;
};

const value=id=>$(id).value;

let dark=false;
try{
  dark=localStorage.dark==='true';
}catch{}
function theme(d){
  document.body.classList.toggle('dark',d);
  text('theme',d?'Light mode':'Dark mode');
}
theme(location.hash==='#dark'||(!location.hash&&dark));
$('theme').onclick=()=>{
  const d=!document.body.classList.contains('dark');
  theme(d);
  try{localStorage.dark=String(d)}catch{}
};




const form=$('create'),limit=100;
const phases={readyNow:'Ready now',delayed:'Delayed',leased:'Leased',active:'Leased',expired:'Expired',done:'Completed',poison:'Quarantined'};
let data=null,offset=0,serial=0,busy=false,live=false,review=null,pending=null,filtered=[],last='',tenantKey='';
function duration(ms){
  if(ms==null)return '—';
  const sec=Math.max(0,Math.floor(ms/1000));
  if(sec<60)return sec+'s';
  if(sec<3600)return Math.floor(sec/60)+'m '+sec%60+'s';
  return Math.floor(sec/3600)+'h '+Math.floor(sec/60)%60+'m';
}
function notice(msg,error=false){
  text('notice',msg);
  $('notice').className=error?'warning':'info';
}
function controls(){
  $('pause').disabled=busy||!live;
  $('submit').disabled=busy||!live;
  $('inputs').disabled=busy||!!pending;
  text('submit',pending?'Retry same job ID':'Queue job');
  show('attempt',pending);
  if(pending)text('attempt','Unconfirmed job '+pending.id+'. Retry with the same ID before editing this job.');
  for(const b of document.querySelectorAll('.redrive'))b.disabled=busy||!live;
  if(review){
    const current=data?.jobs.find(j=>j.id===review.id);
    const valid=current?.state==='poison'&&current.fence===review.fence;
    $('confirm').disabled=busy||!live||!valid;
    text('check',!live?'Waiting for a fresh snapshot.':valid?'':'This job changed or left the page. Close and inspect it again.');
  }
}
function pressure(d){
  const s=d.pressure;
  const cards=[
    ['Waiting',s.readyNow+s.delayed,s.readyNow+' ready · '+s.delayed+' delayed'],
    ['Leased',s.leased,s.expiredLeases+' expired separately',s.expiredLeases],
    ['Completed',s.done,s.total+' total jobs'],
    ['Quarantined',s.poison,s.poison?'Inspect before redrive':'No failed jobs to review',s.poison]
  ];
  $('stats').replaceChildren(...cards.map(([label,n,caption,alert])=>{
    const section=el('section',null,alert?'alert':'');
    section.append(el('small',label),el('output',n),el('p',caption));
    return section;
  }));
  $('pressure').replaceChildren(...[
    ['Eligible now',s.eligible],['Oldest eligible wait',duration(s.oldestWaitingMs)],['Next due',duration(s.nextDueMs)],
    ['Priority aged',s.aged],['Retry queue',s.retries],['Expired leases',s.expiredLeases],['Attempts exhausted',s.exhausted]
  ].map(([label,n])=>{
    const line=el('div');
    line.append(el('small',label),el('b',n));
    return line;
  }));
  $('diagnostics').replaceChildren(...d.diagnostics.map(msg=>el('li',msg)));
  const ingress=[['Received','received'],['Created','created'],['Duplicates','duplicates'],['Invalid','invalid'],['Conflicts','conflicts'],['Acknowledged','acknowledged'],['Retries','retries'],['Ack failures','ackFailures']];
  $('ingress').replaceChildren(...ingress.map(([label,key])=>{
    const line=el('div');
    line.append(el('dt',label),el('dd',d.ingress[key]));
    return line;
  }));
}
function tenants(list){
  const selected=value('tenant');
  const names=list.map(x=>x.tenant).sort();
  const key=JSON.stringify(names);
  if(key!==tenantKey){
    $('tenant').replaceChildren(new Option('All tenants',''),...names.map(n=>new Option(n,n)));
    $('tenant').value=selected;
    tenantKey=key;
  }
  const target=$('tenants');
  const existing=new Map([...target.children].map(div=>[div.dataset.tenant,div]));
  const max=list.reduce((n,t)=>Math.max(n,t.total-t.done),1);
  if(!list.length){text('tenants','No tenants yet.');return}
  if(!existing.size)target.replaceChildren();
  list.forEach((t,i)=>{
    const counts=[t.readyNow,t.delayed,t.leased,t.expiredLeases,t.poison];
    let div=existing.get(t.tenant);
    if(!div){
      div=el('div');
      div.dataset.tenant=t.tenant;
      const b=el('button',t.tenant);
      b.onclick=()=>{
        $('tenant').value=t.tenant;
        $('phase').value=$('q').value='';
        page(0);
        $('tenant').focus();
      };
      const row=el('div',null,'row');
      row.append(b,el('small'));
      const meter=el('div',null,'meter');
      meter.setAttribute('aria-hidden','true');
      meter.append(...counts.map(()=>el('i')));
      div.append(row,meter,el('p'));
    }
    if(target.children[i]!==div)target.insertBefore(div,target.children[i]||null);
    div.querySelector('button').setAttribute('aria-pressed',String(t.tenant===selected));
    div.querySelector('small').textContent='Oldest wait '+duration(t.oldestWaitingMs)+' · '+t.done+' completed';
    div.querySelectorAll('i').forEach((bar,n)=>bar.style.width=100*counts[n]/max+'%');
    div.querySelector('p').textContent=t.readyNow+' ready · '+t.delayed+' delayed · '+t.leased+' leased · '+t.expiredLeases+' expired · '+t.poison+' quarantined · '+t.retries+' retries';
  });
}
function inspect(j){
  review=j;
  text('target',j.tenant+' · '+j.id+' · '+j.attempt+' attempts · Fence '+j.fence);
  controls();
  $('review').showModal();
  $('cancel').focus();
}
$('cancel').onclick=()=>$('review').close();
$('review').onclose=()=>review=null;
$('confirm').onclick=()=>{
  const j=review;
  $('review').close();
  post('/redrive/'+j.id+'?expectedFence='+j.fence);
};
function render(){
  if(!data)return;
  const q=value('q').toLowerCase().trim();
  filtered=data.jobs.filter(j=>j.tenant.toLowerCase().includes(q)||j.id.includes(q));
  const key=JSON.stringify(filtered.map(({wait_ms,...item})=>item));
  const rows=$('jobs');
  if(last!==key){
    const focus=document.activeElement;
    const id=focus.closest('#jobs tr')?.dataset.id;
    const open=new Set([...rows.querySelectorAll('details[open]')].map(item=>item.closest('tr').dataset.id));
    rows.replaceChildren();
    for(const j of filtered){
      const r=rows.insertRow();
      r.dataset.id=j.id;
      r.dataset.state=j.state;
      const cell=(label,v)=>{
        const c=r.insertCell();
        c.dataset.label=label;
        if(v!=null)c.textContent=v;
        return c;
      };
      const details=el('details');
      details.open=open.has(j.id);
      details.append(el('summary',j.id.slice(0,8)),el('p',j.id+' · Due '+j.due),el('p',null,'wait'));
      cell('Job ID').append(details);
      cell('Tenant',j.tenant);
      cell('Priority',j.priority===j.effective_priority?j.priority:j.priority+' → '+j.effective_priority);
      cell('State').append(el('span',phases[j.phase]||j.state,'badge '+j.phase));
      cell('Tries',j.attempt);
      cell('Fence',j.fence);
      cell('Words',j.words??'—');
      const action=cell('Action');
      if(j.state==='poison'){
        const b=el('button','Redrive','redrive');
        b.onclick=()=>inspect(j);
        b.setAttribute('aria-label','Redrive job '+j.id.slice(0,8));
        action.append(b);
      }else action.textContent='—';
      if(id===j.id)(r.querySelector(focus.tagName==='BUTTON'?'button':'summary')||r.querySelector('summary')).focus({preventScroll:true});
    }
    last=key;
  }
  rows.querySelectorAll('.wait').forEach((e,i)=>e.textContent='Eligible wait '+duration(filtered[i].wait_ms));
  show('empty',!filtered.length);
  text('empty',q||value('phase')||value('tenant')?'No matching jobs on this page.':'No jobs yet. Submit text to see its word count.');
  const range=data.matched?(offset+1)+'–'+(offset+data.jobs.length)+' of '+data.matched:'0 jobs';
  if($('count').textContent!==range+(q?' · '+filtered.length+' shown':''))text('count',range+(q?' · '+filtered.length+' shown':''));
  $('prev').disabled=!offset;
  $('next').disabled=offset+limit>=data.matched;
  $('export').disabled=!filtered.length;
  controls();
}
async function refresh(){
  const ticket=++serial;
  const params=new URLSearchParams({tenant:value('tenant'),state:value('phase'),offset,limit});
  try{
    const response=await fetch('/api?'+params,{cache:'no-store'});
    if(!response.ok)throw Error();
    const d=await response.json();
    if(ticket!==serial)return;
    if(offset&&offset>=d.matched){offset=0;return refresh()}
    data=d;
    live=true;
    text('health',d.paused?'Worker paused':'Worker running');
    text('pause',d.paused?'Resume worker':'Pause worker');
    text('asOf','Snapshot '+new Date(d.asOf).toLocaleTimeString()+' · Every 2s');
    text('broker','ElasticMQ · '+d.broker+' · '+d.inbox);
    pressure(d);
    tenants(d.tenants);
    render();
  }catch{
    if(ticket!==serial)return;
    live=false;
    text('health','Disconnected · retrying');
    controls();
  }
}
function page(next){
  offset=next;
  data=null;
  last='';
  $('jobs').replaceChildren();
  $('next').disabled=$('prev').disabled=$('export').disabled=true;
  show('empty',true);
  text('empty','Loading jobs…');
  text('count','');
  live=false;
  controls();
  refresh();
}
$('all').onclick=()=>{
  $('tenant').value=$('phase').value=$('q').value='';
  page(0);
};
$('tenant').onchange=$('phase').onchange=()=>page(0);
$('q').oninput=render;
$('prev').onclick=()=>page(Math.max(0,offset-limit));
$('next').onclick=()=>page(offset+limit);
$('export').onclick=()=>{
  const keys=['id','tenant','priority','effective_priority','state','phase','attempt','fence','due','wait_ms','words'];
  const escape=v=>{
    const raw=String(v??'');
    const safe=typeof v==='string'&&/^[+=@-]/.test(raw)?"'"+raw:raw;
    return '"'+safe.replaceAll('"','""')+'"';
  };
  const csv=[keys,...filtered.map(j=>keys.map(k=>j[k]))].map(row=>row.map(escape).join(',')).join('\r\n');
  const url=URL.createObjectURL(new Blob([csv],{type:'text/csv;charset=utf-8'}));
  const a=el('a');
  a.href=url;
  a.download='queue-'+offset+'.csv';
  a.click();
  setTimeout(()=>URL.revokeObjectURL(url),30000);
};
async function post(path,job){
  if(busy||!live)return;
  busy=true;
  controls();
  try{
    const r=await fetch('/api'+path,{method:'POST',headers:{'X-Queue':'local','Content-Type':'application/json'},body:JSON.stringify(job)});
    if(!r.ok){
      const message=await r.json().catch(()=>null);
      if(job&&r.status>=400&&r.status<500)pending=null;
      notice(r.status===409&&!job?'Redrive rejected. State or fence changed. Inspect the refreshed job.':
        message?.detail||'Request rejected ('+r.status+'). Check the queue.',true);
    }else if(job){
      const result=await r.json();
      pending=null;
      notice(result.created?'Job accepted · '+job.id.slice(0,8):'Job already accepted · '+job.id.slice(0,8));
      form.elements.body.value='';
      offset=0;
      $('tenant').value=$('phase').value=$('q').value='';
    }else notice(path.startsWith('/redrive')?'Queue updated · Job redriven':'Queue updated');
  }catch{
    notice('Outcome unknown. Check the refreshed queue.'+(job?' Retry with the same ID.':''),true);
  }finally{
    busy=false;
    live=false;
    controls();
    await refresh();
  }
}
$('pause').onclick=()=>post('/pause/'+!data.paused);
form.onsubmit=e=>{
  e.preventDefault();
  if(busy||!live)return;
  if(!pending){
    const job=Object.fromEntries(new FormData(form));
    if(!job.body.trim()){notice('Enter some text to count.',true);form.elements.body.focus();return}
    pending={...job,priority:Number(job.priority),delaySeconds:Number(job.delaySeconds),id:crypto.randomUUID()};
  }
  post('/jobs',pending);
};
async function poll(){if(!busy)await refresh();setTimeout(poll,2000)}
poll();
