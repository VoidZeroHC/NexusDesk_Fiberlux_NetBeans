/* NexusDesk 1.0 - interfaz de 7 módulos consumiendo API Java real */
const $=s=>document.querySelector(s), $$=s=>[...document.querySelectorAll(s)];
const state={user:null,csrf:'',page:'dashboard',selected:null,tickets:[],technicians:[],clients:[],dash:null,priority:'P1',reportPeriod:'mes',reportTech:'todos'};
const MAX_FILE_BYTES=2*1024*1024;
const ALLOWED_MIME=['image/png','image/jpeg','application/pdf','text/plain'];
const ALLOWED_EXT=['png','jpg','jpeg','pdf','txt'];
const CATEGORY_PRIORITY={'Fibra óptica':'P1','BGP / Enrutamiento':'P1','Latencia':'P2','CPE / Switch':'P2','Monitoreo':'P4','Otros':'P3'};
const CATEGORIES=['Fibra óptica','Latencia','CPE / Switch','Monitoreo','BGP / Enrutamiento','Otros'];
const fmt=v=>v==null?'':String(v);
const esc=v=>fmt(v).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;');
const fmtDate=v=>v?new Date(v).toLocaleString('es-PE',{dateStyle:'short',timeStyle:'short'}):'—';
const minutes=n=>{let s=n<0?'-':'';n=Math.abs(n);return s+Math.floor(n/60)+'h '+String(n%60).padStart(2,'0')+'m';};
const priorityName={P1:'P1 · Crítica',P2:'P2 · Alta',P3:'P3 · Media',P4:'P4 · Baja'};
const statusName={ABIERTO:'Sin asignar',ASIGNADO:'Asignado',EN_PROCESO:'En proceso',ESCALADO:'Escalado',RESUELTO:'Resuelto',CERRADO:'Cerrado'};
const tipoName={INCIDENCIA:'Incidencia',SOLICITUD:'Solicitud'};
const priorityTag=p=>`<span class="tag ${esc(p?.toLowerCase())}">${esc(priorityName[p]||p)}</span>`;
const statusTag=s=>`<span class="tag ${s==='CERRADO'||s==='RESUELTO'?'green':s==='ESCALADO'?'red':s==='EN_PROCESO'?'purple':'gray'}">${esc(statusName[s]||s)}</span>`;
const tipoTag=t=>`<span class="tag ${t==='SOLICITUD'?'teal':'amber'}">${esc(tipoName[t]||'Incidencia')}</span>`;
const starsText=n=>'★'.repeat(Math.max(0,Math.min(5,n)))+'☆'.repeat(Math.max(0,5-Math.max(0,Math.min(5,n))));

function toast(msg,error=false){const el=$('#toast');el.textContent=msg;el.className='toast'+(error?' error':'');clearTimeout(window.toastTimeout);window.toastTimeout=setTimeout(()=>el.classList.add('hidden'),4500);}
async function api(url,method='GET',body=null){
 const options={method,credentials:'same-origin',headers:{}};
 if(body!==null){options.headers['Content-Type']='application/json';options.body=JSON.stringify(body);}
 if(!['GET','HEAD'].includes(method))options.headers['X-CSRF-Token']=state.csrf;
 const res=await fetch(url,options);
 let out;
 try{out=await res.json();}catch{throw new Error('El servidor devolvió un formato inválido');}
 if(!res.ok){if(res.status===401&&url!='/api/auth/login')showLogin();throw new Error(out.error||'Operación rechazada');}
 return out.data??out;
}
function renderTitle(kicker,title,desc,actions=''){return `<div class="page-title"><div><div class="breadcrumb">NexusDesk / ${esc(kicker)}</div><h1>${title}</h1><p>${desc}</p></div>${actions?`<div class="page-actions">${actions}</div>`:''}</div>`;}
function loading(){$('#main').innerHTML='<div class="loading">Cargando información...</div>';}
function showLogin(){$('#appView').classList.add('hidden');$('#loginView').classList.remove('hidden');state.user=null;state.csrf='';}
function showApp(user,csrf){
 state.user=user;state.csrf=csrf;
 $('#loginView').classList.add('hidden');$('#appView').classList.remove('hidden');
 $('#userName').textContent=user.nombre;
 $('#userRole').textContent=user.rol==='ADMINISTRADOR'?'Administrador NOC':user.rol==='TECNICO'?'Técnico NOC':'Cliente corporativo';
 $('#avatar').textContent=user.nombre.split(' ').map(x=>x[0]).slice(0,2).join('');
 $$('.only-admin').forEach(x=>x.classList.toggle('hidden',user.rol!=='ADMINISTRADOR'));
 $$('.no-tech').forEach(x=>x.classList.toggle('hidden',user.rol==='TECNICO'));
 $$('.admin-tech').forEach(x=>x.classList.toggle('hidden',user.rol==='CLIENTE'));
 navigate('dashboard');
}
function navigate(page){
 if(!state.user)return;
 if(page==='usuarios'&&state.user.rol!=='ADMINISTRADOR')return toast('Solo administradores',true);
 if(page==='reporte'&&state.user.rol==='CLIENTE')return toast('No cuenta con acceso a reportes',true);
 if(page==='nuevo'&&state.user.rol==='TECNICO')return toast('Registro disponible para clientes y administradores',true);
 state.page=page;
 $$('.nav').forEach(x=>x.classList.toggle('active',x.dataset.page===page));
 $('.sidebar').classList.remove('open');
 loading();
 const pages={dashboard:dashboard,nuevo:newTicket,kanban:kanban,detalle:detail,usuarios:users,reporte:report};
 pages[page]?.().catch(e=>{console.error(e);$('#main').innerHTML=`<div class="card pad">${esc(e.message)}</div>`;toast(e.message,true);});
}
async function loadTickets(){state.tickets=await api('/api/tickets');return state.tickets;}
async function loadTechs(){state.technicians=await api('/api/tecnicos');return state.technicians;}

function rowTicket(t){
 return `<tr><td><a href="#" class="ticket-link" data-id="${t.id}"><b>${esc(t.codigo)}</b></a><div>${tipoTag(t.tipo)}</div></td><td><b>${esc(t.cliente)}</b><div class="muted tiny">${esc(t.sede||'Sede corporativa')}</div></td><td>${esc(t.titulo)}</td><td>${priorityTag(t.prioridad)}</td><td>${statusTag(t.estado)}</td><td><b class="${t.sla.restanteMin<0?'danger-text':''}">${minutes(t.sla.restanteMin)}</b></td><td><button class="btn secondary small-btn ticket-link" data-id="${t.id}">Ver detalle</button></td></tr>`;
}

async function dashboard(){
 const [d,ts]=await Promise.all([api('/api/dashboard'),loadTickets()]);
 state.dash=d;
 $('#alertBubble').textContent=d.riesgo;
 const cat=Object.entries(d.categorias).sort((a,b)=>b[1]-a[1]),max=Math.max(1,...cat.map(x=>x[1]));
 const sev=d.severidad,total=Math.max(1,d.total);
 const p1=100*(sev.P1||0)/total,p2=100*(sev.P2||0)/total,p3=100*(sev.P3||0)/total;
 $('#main').innerHTML=renderTitle('NOC Fiberlux Lima','Panel de Control de Incidencias','Monitoreo operativo, priorización de incidentes y cumplimiento de niveles de servicio.',`<button class="btn secondary" id="refreshDash">⟳ Actualizar</button>${state.user.rol!=='TECNICO'?'<button class="btn primary" data-page="nuevo">＋ Nuevo Ticket</button>':''}`)+`
 <div class="grid cols4"><article class="card kpi"><span class="kpi-icon">▣</span><div class="kpi-name">TICKETS ABIERTOS</div><strong>${d.abiertos}</strong><small>${d.incidencias||0} incidencias · ${d.solicitudes||0} solicitudes</small></article><article class="card kpi danger-kpi"><span class="kpi-icon">◷</span><div class="kpi-name">EN RIESGO DE SLA</div><strong>${d.riesgo}</strong><span class="tag red">Atención prioritaria</span></article><article class="card kpi success-kpi"><span class="kpi-icon">◉</span><div class="kpi-name">TICKETS RESUELTOS</div><strong>${d.resueltos}</strong><small>${d.cerrados} cerrados · ${d.encuestasRespondidas||0} encuestas</small></article><article class="card kpi"><span class="kpi-icon">⬡</span><div class="kpi-name">% CUMPLIMIENTO SLA</div><strong>${d.slaPct}%</strong><span class="tag ${d.slaPct>=95?'green':'amber'}">Meta referencia: 95%</span><div class="line" style="margin-top:10px"><span style="width:${d.slaPct}%"></span></div></article></div>
 <div class="dash-lower"><div class="card pad"><div class="section-title"><h2>Tickets por Categoría de Enlace</h2><small>${d.total} eventos registrados</small></div><p class="xs muted">Distribución técnica de incidencias y solicitudes de operaciones.</p>${cat.map(([label,n],i)=>`<div class="chart-row"><div class="label"><span class="left-dot" style="background:${['#08a5df','#bc1d24','#534ddb','#65728b','#006c91'][i%5]}"></span>${esc(label)}</div><div class="line"><span style="width:${100*n/max}%;background:${['#08a5df','#bc1d24','#534ddb','#65728b','#006c91'][i%5]}"></span></div><div class="value">${n} (${(100*n/total).toFixed(1)}%)</div></div>`).join('')||'<div class="empty">Sin tickets</div>'}<div class="panel-muted">◈ Dashboard alimentado por registros reales del backend Java.</div></div>
 <div class="card pad"><div class="section-title"><h2>Distribución por Severidad</h2><small>Matriz de prioridades</small></div><div class="donut-layout"><div class="donut" style="background:conic-gradient(#bd2026 0 ${p1}%,#eeb033 ${p1}% ${p1+p2}%,#08a5df ${p1+p2}% ${p1+p2+p3}%,#65728b ${p1+p2+p3}% 100%)"><div class="donut-center"><strong>${d.total}</strong><small>Total tickets</small></div></div></div><div class="severity-legend">${['P1','P2','P3','P4'].map((p,i)=>`<span><span><i style="background:${['#bd2026','#eeb033','#08a5df','#65728b'][i]}"></i>${p} ${priorityName[p].split('·')[1]}</span><b>${sev[p]||0}</b></span>`).join('')}</div><div class="panel-muted" style="margin-top:14px">SLA P1: 2h · P2: 4h · P3: 8h · P4: 24h</div></div></div>
 <div class="card" style="margin-top:16px"><div class="section-title" style="padding:21px 20px 0"><div><h2>Tickets con Seguimiento Prioritario</h2><p class="muted xs">Alertas calculadas según vencimiento real del SLA</p></div><button class="btn secondary small-btn" data-page="kanban">Ver tablero →</button></div><div class="table-wrap"><table><thead><tr><th>CODIGO</th><th>CLIENTE</th><th>ASUNTO</th><th>PRIORIDAD</th><th>ESTADO</th><th>RESTANTE SLA</th><th>ACCIÓN</th></tr></thead><tbody>${ts.filter(t=>['EN_RIESGO','VENCIDO'].includes(t.sla.estado)).slice(0,6).map(rowTicket).join('')||`<tr><td colspan="7" class="empty">No existen tickets próximos a vencer según el periodo actual.</td></tr>`}</tbody></table></div></div>`;
 $('#refreshDash').onclick=()=>navigate('dashboard');
}

function validateClientFile(file){
 if(!file)return{ok:true,mime:''};
 const name=file.name||'';
 if(!name||name.length>100||name.includes('/')||name.includes('\\')||name.includes('..')){
  return{ok:false,error:'Nombre de archivo inválido'};
 }
 const parts=name.toLowerCase().split('.');
 if(parts.length<2)return{ok:false,error:'El archivo debe tener extensión (.png, .jpg, .pdf, .txt)'};
 const ext=parts[parts.length-1];
 if(!ALLOWED_EXT.includes(ext)){
  return{ok:false,error:'Formato no permitido. Use PNG, JPG, PDF o TXT'};
 }
 const dangerous=['exe','bat','cmd','sh','ps1','vbs','js','mjs','php','jsp','asp','aspx','html','htm','svg','jar','dll'];
 if(parts.slice(1).some(p=>dangerous.includes(p))){
  return{ok:false,error:'Extensión de archivo no segura rechazada'};
 }
 if(file.size<=0)return{ok:false,error:'El archivo está vacío'};
 if(file.size>MAX_FILE_BYTES)return{ok:false,error:'El archivo supera el límite máximo de 2 MB'};
 let mime=file.type;
 if(!mime){
  mime=ext==='png'?'image/png':(ext==='jpg'||ext==='jpeg')?'image/jpeg':ext==='pdf'?'application/pdf':'text/plain';
 }
 if(!ALLOWED_MIME.includes(mime))return{ok:false,error:'Tipo MIME no admitido ('+mime+')'};
 const expectedMime=ext==='png'?'image/png':(ext==='jpg'||ext==='jpeg')?'image/jpeg':ext==='pdf'?'application/pdf':'text/plain';
 if(mime!==expectedMime)return{ok:false,error:'La extensión del archivo no coincide con su tipo MIME'};
 return{ok:true,mime};
}

async function newTicket(){
 const isAdmin=state.user.rol==='ADMINISTRADOR';
 const [clientsRes,circuitRes]=await Promise.all([
  isAdmin?api('/api/clientes'):Promise.resolve([]),
  api('/api/tickets/next-circuit').catch(()=>({enlace:'FLX-LNK-AUTO'}))
 ]);
 if(isAdmin)state.clients=clientsRes;
 const nextCircuit=circuitRes?.enlace||'FLX-LNK-AUTO';
 const defaultCat=CATEGORIES[0];
 const defaultPrio=CATEGORY_PRIORITY[defaultCat]||'P1';

 $('#main').innerHTML=renderTitle('Gestión de tickets / Nuevo registro','Registro de Nueva Incidencia / Solicitud de Soporte','Seleccione si registra una incidencia o solicitud; el sistema asignará código único de circuito y técnico libre por especialidad.',`<button class="btn outline" data-page="dashboard">← Volver</button>`)+`
 <div class="panel-muted" style="margin-bottom:16px"><b>GARANTÍAS DE RESOLUCIÓN SEGÚN PRIORIDAD SLA</b><div style="display:flex;gap:9px;flex-wrap:wrap;margin-top:12px">${['P1','P2','P3','P4'].map((p,i)=>`<span class="tag ${p.toLowerCase()}">${priorityName[p]} · ${[2,4,8,24][i]}h</span>`).join('')}</div></div>
 <div class="split-page"><form id="createTicketForm" class="stack" novalidate>
 <div class="card pad" style="margin-bottom:0">
  <label class="bold xs" style="display:block;margin-bottom:10px">Tipo de Ticket <small style="color:#c32a33">*</small></label>
  <input type="hidden" name="tipo" id="ticketTypeInput" value="INCIDENCIA">
  <div class="type-tabs">
   <button type="button" class="type-tab active" data-ticket-type="INCIDENCIA">⚡ Incidencia<small>Falla, corte, intermitencia o degradación de servicio</small></button>
   <button type="button" class="type-tab" data-ticket-type="SOLICITUD">📋 Solicitud<small>Requerimiento técnico, configuración o monitoreo</small></button>
  </div>
 </div>
 <section class="card form-section"><div class="section-title"><h2><span class="number">1</span> Datos del Cliente y Servicio Afectado</h2><small>Información corporativa</small></div><div class="form-grid">${isAdmin?`<div class="form-field full"><label>Cliente corporativo <small>*</small></label><select name="clienteId" required>${state.clients.map(c=>`<option value="${c.id}">${esc(c.empresa)} (${esc(c.correo)})</option>`).join('')}</select></div>`:`<div class="form-field full"><label>Cliente corporativo</label><input class="readonly-field" readonly value="${esc(state.user.empresa)}"></div>`}<div class="form-field"><label>Código de circuito o enlace</label><input name="enlace" class="readonly-field" readonly value="${esc(nextCircuit)}"><small class="muted tiny">Generado automáticamente por el servidor (único FLX-LNK-XXXX)</small></div><div class="form-field"><label>Servicio afectado</label><input name="servicio" placeholder="Internet dedicado / Fibra óptica" maxlength="90"></div><div class="form-field full"><label>Sede o dirección de enlace</label><input name="sede" placeholder="Distrito o sede corporativa" maxlength="100"></div></div></section>
 <section class="card form-section"><div class="section-title"><h2><span class="number">2</span> Clasificación Técnica y Nivel de Prioridad</h2><small>Asignación automática por especialidad</small></div><div class="form-field" style="margin-bottom:17px"><label>Categoría del incidente <small>*</small></label><select name="categoria" id="categoriaSelect" required>${CATEGORIES.map(x=>`<option value="${esc(x)}">${esc(x)}</option>`).join('')}</select></div><div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap"><label class="bold xs">Nivel de prioridad SLA</label><span class="tag" id="priorityHint">Regla automática para ${esc(defaultCat)}: ${defaultPrio}</span></div><div class="priority-grid" style="margin-top:10px">${['P1','P2','P3','P4'].map((p,i)=>`<label class="priority-option ${p.toLowerCase()} ${p===defaultPrio?'selected':''}" data-priority="${p}"><input type="radio" name="prioridad" value="${p}" ${p===defaultPrio?'checked':''}><strong>${p}</strong><small>${['Crítica · Interrupción total','Alta · Degradación grave','Media · Afectación parcial','Baja · Requerimiento'][i]}</small><small>SLA: ${[2,4,8,24][i]} horas</small></label>`).join('')}</div></section>
 <section class="card form-section"><div class="section-title"><h2><span class="number">3</span> Descripción Técnica y Evidencias</h2><small>Detalle del ticket</small></div><div class="form-grid"><div class="form-field full"><label id="titleLabel">Título de la incidencia <small>*</small></label><input name="titulo" id="tituloInput" maxlength="150" minlength="8" required placeholder="Ej. Enlace principal sin conectividad"></div><div class="form-field full"><label>Descripción técnica <small>*</small></label><textarea name="descripcion" id="descInput" minlength="12" maxlength="4000" required placeholder="Indique síntomas, servicio afectado, hora aproximada y pruebas realizadas..."></textarea></div><div class="form-field full"><label>Adjuntar evidencia (máximo 2 MB · PNG, JPG, PDF o TXT)</label><input type="file" id="ticketFile" accept=".png,.jpg,.jpeg,.pdf,.txt,image/png,image/jpeg,application/pdf,text/plain" style="background:#eef5ff;padding:18px"><div id="fileHint" class="file-hint muted">Opcional. Máximo 2 MB. Se almacenará con copia de respaldo automática.</div></div></div></section>
 <div class="submit-row"><button type="button" class="btn outline" data-page="dashboard">Cancelar</button><button class="btn primary" type="submit">➤ Registrar ticket y generar código FLX</button></div></form>
 <aside class="stack"><div class="aside-info"><div class="eyebrow" style="color:#9de5fb">◉ CENTRAL NOC 24/7</div><h3>¿Avería masiva o corte de enlace crítico?</h3><p>La plataforma sugiere automáticamente la prioridad SLA según la categoría y asigna un técnico libre especializado.</p><div class="phone">(01) 710-5000 · Mesa NOC</div></div><div class="card pad"><div class="section-title"><h2>Consejos para agilizar la atención</h2></div><ul class="help-list"><li>Elija <b>Incidencia</b> para fallas o <b>Solicitud</b> para requerimientos.</li><li>El código de circuito <b>FLX-LNK-XXXX</b> se asigna automáticamente.</li><li>La prioridad SLA se sugiere por categoría y puede ajustarse manualmente.</li><li>Si no hay técnico libre de la especialidad, quedará pendiente en cola.</li></ul></div></aside></div>`;

 function selectPriority(prio,manual=false){
  $$('.priority-option').forEach(x=>{
   const match=x.dataset.priority===prio;
   x.classList.toggle('selected',match);
   x.querySelector('input').checked=match;
  });
  const cat=$('#categoriaSelect').value;
  $('#priorityHint').textContent=manual
    ?`Prioridad ${prio} seleccionada manualmente`
    :`Regla automática para ${cat}: ${prio}`;
 }

 $$('.type-tab').forEach(btn=>btn.onclick=()=>{
  $$('.type-tab').forEach(x=>x.classList.remove('active'));
  btn.classList.add('active');
  const tipo=btn.dataset.ticketType;
  $('#ticketTypeInput').value=tipo;
  $('#titleLabel').innerHTML=(tipo==='SOLICITUD'?'Título de la solicitud':'Título de la incidencia')+' <small>*</small>';
  $('#tituloInput').placeholder=tipo==='SOLICITUD'?'Ej. Solicitud de monitoreo SNMP en enlace':'Ej. Enlace principal sin conectividad';
 });

 $('#categoriaSelect').onchange=e=>{
  const autoPrio=CATEGORY_PRIORITY[e.target.value]||'P3';
  selectPriority(autoPrio,false);
 };

 $$('.priority-option').forEach(el=>el.onclick=()=>selectPriority(el.dataset.priority,true));

 $('#ticketFile').onchange=e=>{
  const f=e.target.files[0];
  const hint=$('#fileHint');
  if(!f){hint.textContent='Opcional. Máximo 2 MB. Se almacenará con copia de respaldo automática.';hint.className='file-hint muted';return;}
  const v=validateClientFile(f);
  if(!v.ok){hint.textContent='✖ '+v.error;hint.className='file-hint error';toast(v.error,true);}
  else{hint.textContent=`✓ Archivo válido: ${f.name} (${Math.max(1,Math.round(f.size/1024))} KB)`;hint.className='file-hint ok';}
 };

 $('#createTicketForm').onsubmit=async e=>{
  e.preventDefault();
  const f=e.target,fd=new FormData(f);
  const obj=Object.fromEntries(fd.entries());
  obj.titulo=(obj.titulo||'').trim();
  obj.descripcion=(obj.descripcion||'').trim();
  obj.servicio=(obj.servicio||'').trim();
  obj.sede=(obj.sede||'').trim();
  if(!['INCIDENCIA','SOLICITUD'].includes(obj.tipo))return toast('Seleccione un tipo de ticket válido',true);
  if(!CATEGORIES.includes(obj.categoria))return toast('Seleccione una categoría válida',true);
  if(!['P1','P2','P3','P4'].includes(obj.prioridad))return toast('Seleccione una prioridad SLA válida',true);
  if(obj.titulo.length<8||obj.titulo.length>150)return toast('El título debe tener entre 8 y 150 caracteres',true);
  if(obj.descripcion.length<12||obj.descripcion.length>4000)return toast('La descripción técnica debe tener entre 12 y 4000 caracteres',true);
  if(obj.servicio.length>90)return toast('El campo servicio no debe superar 90 caracteres',true);
  if(obj.sede.length>100)return toast('El campo sede no debe superar 100 caracteres',true);
  if(isAdmin){
   obj.clienteId=Number(obj.clienteId);
   if(!obj.clienteId||obj.clienteId<=0)return toast('Seleccione un cliente corporativo válido',true);
  }
  const file=$('#ticketFile').files[0];
  if(file){
   const fv=validateClientFile(file);
   if(!fv.ok)return toast(fv.error,true);
  }

  const btn=f.querySelector('[type=submit]');btn.disabled=true;
  try{
   const t=await api('/api/tickets','POST',obj);
   if(file){
    try{await uploadFile(t.id,file);}
    catch(ex){toast('Ticket '+t.codigo+' creado, pero adjunto rechazado: '+ex.message,true);}
   }
   state.selected=t.id;
   if(t.avisoAsignacion)toast(`Ticket ${t.codigo} registrado. ${t.avisoAsignacion}`);
   else toast(`Ticket ${t.codigo} (${tipoName[t.tipo]}) registrado y asignado a ${t.tecnico}`);
   navigate('detalle');
  }catch(err){toast(err.message,true);}
  finally{btn.disabled=false;}
 };
}

async function uploadFile(id,file){
 const v=validateClientFile(file);
 if(!v.ok)throw new Error(v.error);
 const base64=await new Promise((resolve,reject)=>{
  const reader=new FileReader();
  reader.onload=()=>resolve(reader.result.split(',')[1]);
  reader.onerror=()=>reject(new Error('No se pudo leer el archivo'));
  reader.readAsDataURL(file);
 });
 return api(`/api/tickets/${id}/adjuntos`,'POST',{nombre:file.name,mime:v.mime,base64});
}

function renderAuditEvent(a){
 const isComment=a.accion==='COMENTARIO';
 if(isComment){
  const cls=a.interno?'internal':'public-comment';
  const badge=a.interno?'<span class="tag amber">Nota interna</span>':'<span class="tag">Comentario público</span>';
  const title=a.interno?`Nota interna · ${esc(a.autor)}`:`COMENTARIO · ${esc(a.autor)}`;
  return `<div class="event ${cls}"><h4>${title} ${badge}</h4><small>${fmtDate(a.fecha)}</small><p>${esc(a.detalle)}</p></div>`;
 }
 const label=a.accion.replaceAll('_',' ');
 return `<div class="event"><h4>${esc(label)}</h4><small>${fmtDate(a.fecha)} · ${esc(a.autor)}</small><p>${esc(a.detalle)}</p></div>`;
}

async function detail(){
 await Promise.all([loadTickets(),loadTechs()]);
 const ts=state.tickets;
 let id=state.selected;
 if(!id||!ts.some(t=>t.id===id))id=ts[0]?.id;
 if(!id){$('#main').innerHTML=renderTitle('Incidencias','Detalle y seguimiento','No hay tickets para el perfil actual.')+'<div class="card pad empty">Cree una incidencia o solicitud para iniciar seguimiento.</div>';return;}
 state.selected=id;
 const t=await api('/api/tickets/'+id);
 const s=t.sla;
 const isAdmin=state.user.rol==='ADMINISTRADOR',isTech=state.user.rol==='TECNICO',isClient=state.user.rol==='CLIENTE';
 const assignedIds=t.tecnicosIds||[];
 const assignedTechs=t.tecnicos||[];
 const availableTechs=state.technicians.filter(u=>!assignedIds.includes(u.id));
 const canEditAssign=isAdmin&&t.estado!=='CERRADO'&&t.estado!=='RESUELTO';
 const actions=`${(isAdmin||isTech)&&t.estado!=='CERRADO'?`<select id="stateSelect" class="field" style="width:160px">${['ASIGNADO','EN_PROCESO','ESCALADO','RESUELTO',...(t.estado==='RESUELTO'?['CERRADO']:[])].map(x=>`<option value="${x}" ${t.estado===x?'selected':''}>${esc(statusName[x])}</option>`).join('')}</select><button class="btn primary" id="stateUpdate">Actualizar estado</button>`:''}<button class="btn outline" data-page="kanban">Ver tablero</button>`;

 $('#main').innerHTML=`<div class="breadcrumb">NexusDesk / Gestión de tickets / ${esc(t.codigo)}</div>
 <div class="detail-head"><div><h1>#${esc(t.codigo)}: ${esc(t.titulo)}</h1><div class="detail-badges">${tipoTag(t.tipo)} ${statusTag(t.estado)} ${priorityTag(t.prioridad)} <span class="tag ${s.estado==='VENCIDO'||s.estado==='EN_RIESGO'?'red':'amber'}">◷ SLA: ${minutes(s.restanteMin)} · ${esc(s.estado)}</span>${t.encuestaRespondida?`<span class="tag green">★ ${t.calificacion}/5 Satisfacción</span>`:''}</div></div><div class="page-actions">${actions}</div></div>
 <div class="panel-muted" style="margin:18px 0">◈ <b>${esc(t.categoria)}</b> · ${esc(t.servicio||'Servicio de conectividad')} · ${esc(t.sede||'Sede no especificada')} · Circuito: <b>${esc(t.enlace||'No informado')}</b></div>
 <div class="detail-grid"><div class="stack">
  <div class="card pad"><div class="section-title"><h2>Detalle de la Afectación Reportada</h2><span class="tag gray">Tipo: ${esc(tipoName[t.tipo]||'Incidencia')}</span></div><p style="line-height:1.8;white-space:pre-wrap">${esc(t.descripcion)}</p><div class="detail-meta"><div><small>CLIENTE</small><b>${esc(t.cliente)}</b></div><div><small>FECHA DE APERTURA</small><b>${fmtDate(t.creado)}</b></div><div><small>TÉCNICO(S) ASIGNADO(S)</small><b>${esc(t.tecnico)}</b></div></div></div>
  <div class="card pad"><div class="section-title"><h2>◈ Línea de Tiempo Operativa</h2><small>${t.auditoria.length} eventos</small></div><div class="timeline">${[...t.auditoria].reverse().map(renderAuditEvent).join('')}</div></div>
  ${t.estado!=='CERRADO'?`<div class="card pad"><div class="section-title"><h2>✎ Registrar avance / actualización</h2><small>Comentarios asociados al ticket</small></div><form id="commentForm" novalidate><div class="form-field"><label>Detalle del seguimiento</label><textarea name="texto" id="commentInput" maxlength="2500" required placeholder="Registre avances, diagnóstico técnico o comunicación con el cliente..."></textarea></div>${!isClient?`<label class="xs" style="display:block;margin:12px 0"><input type="checkbox" name="interno"> Guardar como nota interna (oculta al cliente)</label>`:''}<div class="submit-row" style="margin-top:12px"><button class="btn primary" type="submit">Publicar actualización</button></div></form><div class="form-field" style="margin-top:16px"><label>Agregar evidencia (máximo 2 MB · PNG, JPG, PDF, TXT)</label><input id="detailUpload" type="file" accept=".png,.jpg,.jpeg,.pdf,.txt,image/png,image/jpeg,application/pdf,text/plain"></div></div>`:''}
  <div class="card pad"><div class="section-title"><h2>Archivos adjuntos</h2><small>${t.adjuntos.length} evidencias</small></div><div class="attachments">${t.adjuntos.map(a=>`<a href="/api/adjuntos/${a.id}" target="_blank" rel="noopener">◩ ${esc(a.nombre)} (${Math.max(1,Math.round(a.tamano/1024))} KB)</a>`).join('')||'<span class="muted xs">No se han adjuntado archivos</span>'}</div></div>
 </div>
 <aside class="stack">
  <div class="card pad"><div class="section-title"><h2>Cumplimiento de SLA</h2>${priorityTag(t.prioridad)}</div><div class="metric-circle" style="--percent:${s.consumoPct}%"><div>${s.consumoPct}%<small>CONSUMIDO</small></div></div><div class="detail-meta" style="grid-template-columns:1fr 1fr"><div><small>TIEMPO TRANSCURRIDO</small><b>${minutes(s.transcurridoMin)}</b></div><div><small>LÍMITE ACORDADO</small><b>${minutes(s.limiteMin)}</b></div></div><div class="panel-muted">Fecha límite: ${fmtDate(s.fechaLimite)}</div></div>
  <div class="card pad"><div class="section-title"><h2>Datos del Cliente</h2><span class="tag">${esc(t.cliente)}</span></div><p class="muted xs">Código de circuito</p><strong>${esc(t.enlace||'No indicado')}</strong><p class="muted xs">Sede afectada</p><strong>${esc(t.sede||'No indicada')}</strong></div>
  <div class="card pad"><div class="section-title"><h2>Personal asignado</h2><small>${assignedTechs.length} técnico(s)</small></div>
   <div class="tech-list">${assignedTechs.length?assignedTechs.map(u=>`<div class="tech-item"><div><b>◉ ${esc(u.nombre)}</b><small>${esc(u.especialidad||'Soporte NOC')}</small></div>${canEditAssign?`<button type="button" class="btn-icon-remove unassign-tech" data-tech="${u.id}" title="Quitar técnico">✕ Quitar</button>`:''}</div>`).join(''):'<div class="panel-muted">Sin técnicos asignados (pendiente de asignación)</div>'}</div>
   ${canEditAssign?`<div class="form-field" style="margin-top:14px"><label>Agregar técnico disponible</label>${availableTechs.length?`<select id="techSelect">${availableTechs.map(u=>`<option value="${u.id}">${esc(u.nombre)} · ${esc(u.especialidad||'NOC')} (${u.libre?'Libre':u.ticketsActivos+' activo(s)'})</option>`).join('')}</select><button class="btn secondary" id="assignButton">＋ Agregar técnico</button>`:'<div class="panel-muted xs">Todos los técnicos activos ya están asignados a este ticket.</div>'}</div>`:''}
  </div>
  ${t.estado==='RESUELTO'&&(isClient||isAdmin)?`<div class="card pad"><div class="section-title"><h2>Conformidad de atención</h2></div><p class="muted xs">Confirme la solución para cerrar el ticket y habilitar la encuesta.</p><button class="btn primary fill" id="conformButton">✓ Confirmar resolución y cerrar</button></div>`:''}
  ${t.estado==='CERRADO'?`<div class="card pad"><div class="section-title"><h2>Encuesta de satisfacción</h2>${t.encuestaRespondida?`<span class="tag green">${t.calificacion}/5 ★</span>`:'<span class="tag gray">Pendiente</span>'}</div>
   ${t.encuestaRespondida?`<div class="survey-box"><div style="font-size:20px;color:#f5a300;letter-spacing:2px">${starsText(t.calificacion)}</div><p class="xs bold" style="margin:6px 0 4px">Calificación registrada: ${t.calificacion} de 5 estrellas</p>${t.comentarioEncuesta?`<p class="xs muted" style="margin:6px 0">"${esc(t.comentarioEncuesta)}"</p>`:'<p class="xs muted">Sin comentario adicional</p>'}<small class="tiny muted">Respondida el ${fmtDate(t.fechaEncuesta)}</small></div>`
     :(isClient?`<form id="surveyForm" novalidate><p class="xs muted">Califique la atención recibida en este ticket cerrado (solo puede enviarse una vez).</p><input type="hidden" id="surveyRating" value="0"><div class="star-rating" id="starContainer">${[1,2,3,4,5].map(n=>`<button type="button" class="star-btn" data-star="${n}" aria-label="${n} estrellas">★</button>`).join('')}</div><div id="starLabel" class="xs muted" style="margin-bottom:10px">Seleccione de 1 a 5 estrellas</div><div class="form-field"><label>Comentarios de la atención (opcional)</label><textarea id="surveyComment" maxlength="1000" placeholder="Comparta su opinión sobre el servicio..."></textarea></div><button class="btn primary fill" type="submit" style="margin-top:12px">Enviar encuesta de satisfacción</button></form>`
     :'<div class="panel-muted xs">El ticket está cerrado. Encuesta pendiente de respuesta por parte del cliente.</div>')}
  </div>`:''}
 </aside></div>`;

 $('#stateUpdate')?.addEventListener('click',async()=>{try{await api(`/api/tickets/${id}/estado`,'POST',{estado:$('#stateSelect').value});toast('Estado actualizado');detail();}catch(e){toast(e.message,true);}});
 $('#assignButton')?.addEventListener('click',async()=>{
  const techId=Number($('#techSelect').value);
  if(!techId)return toast('Seleccione un técnico válido',true);
  if(assignedIds.includes(techId))return toast('El técnico ya se encuentra asignado a este ticket',true);
  try{await api(`/api/tickets/${id}/asignar`,'POST',{tecnicoId:techId});toast('Técnico agregado al ticket');detail();}
  catch(e){toast(e.message,true);}
 });
 $$('.unassign-tech').forEach(btn=>btn.onclick=async()=>{
  const techId=Number(btn.dataset.tech);
  try{await api(`/api/tickets/${id}/asignar/${techId}`,'DELETE',{});toast('Técnico retirado del ticket');detail();}
  catch(e){toast(e.message,true);}
 });
 $('#conformButton')?.addEventListener('click',async()=>{try{await api(`/api/tickets/${id}/conformidad`,'POST',{});toast('Conformidad registrada y ticket cerrado');detail();}catch(e){toast(e.message,true);}});
 $('#commentForm')?.addEventListener('submit',async e=>{
  e.preventDefault();
  const txt=($('#commentInput').value||'').trim();
  if(!txt)return toast('Ingrese el detalle del seguimiento antes de publicar',true);
  if(txt.length>2500)return toast('El comentario no debe superar 2500 caracteres',true);
  try{await api(`/api/tickets/${id}/comentarios`,'POST',{texto:txt,interno:!!e.target.elements.interno?.checked});toast('Actualización publicada en la línea de tiempo');detail();}
  catch(err){toast(err.message,true);}
 });
 $('#detailUpload')?.addEventListener('change',async e=>{
  const file=e.target.files[0];
  if(!file)return;
  const v=validateClientFile(file);
  if(!v.ok){e.target.value='';return toast(v.error,true);}
  try{await uploadFile(id,file);toast('Evidencia adjuntada y respaldada');detail();}
  catch(err){toast(err.message,true);}
 });

 const ratingLabels=['','1/5 · Muy insatisfecho','2/5 · Insatisfecho','3/5 · Aceptable','4/5 · Satisfecho','5/5 · Excelente'];
 $$('.star-btn').forEach(btn=>btn.onclick=()=>{
  const val=Number(btn.dataset.star);
  $('#surveyRating').value=val;
  $$('.star-btn').forEach(b=>b.classList.toggle('active',Number(b.dataset.star)<=val));
  $('#starLabel').textContent=ratingLabels[val];
 });
 $('#surveyForm')?.addEventListener('submit',async e=>{
  e.preventDefault();
  const val=Number($('#surveyRating').value);
  const comment=($('#surveyComment').value||'').trim();
  if(!Number.isInteger(val)||val<1||val>5)return toast('Seleccione una calificación entre 1 y 5 estrellas',true);
  if(comment.length>1000)return toast('El comentario de la encuesta no debe superar 1000 caracteres',true);
  const btn=e.target.querySelector('[type=submit]');btn.disabled=true;
  try{
   await api(`/api/tickets/${id}/encuesta`,'POST',{calificacion:val,comentario:comment});
   toast('¡Gracias! Encuesta de satisfacción registrada');
   detail();
  }catch(err){toast(err.message,true);btn.disabled=false;}
 });
}

async function kanban(){
 await loadTickets();
 const all=state.tickets;
 const groups=[{name:'Sin asignar',states:['ABIERTO'],color:'#efac00'},{name:'Asignados',states:['ASIGNADO'],color:'#006993'},{name:'En proceso',states:['EN_PROCESO','ESCALADO'],color:'#524add'},{name:'Resueltos',states:['RESUELTO','CERRADO'],color:'#02a777'}];
 $('#main').innerHTML=renderTitle('Gestión de tickets','Tablero de Despacho y Seguimiento','Visualización diferenciada de Incidencias y Solicitudes, cargas de trabajo y estado SLA.',`<button class="btn outline" data-page="dashboard">◴ Dashboard</button>${state.user.rol!=='TECNICO'?'<button class="btn primary" data-page="nuevo">＋ Nuevo ticket</button>':''}`)+
 `<div class="card pad"><div class="ticket-filters"><input class="field search" id="kanbanSearch" placeholder="Buscar por código, cliente, circuito, sede o asunto..."><select class="field" id="kanbanType"><option value="">Todos los tipos</option><option value="INCIDENCIA">Incidencias</option><option value="SOLICITUD">Solicitudes</option></select><select class="field" id="kanbanPriority"><option value="">Todas las prioridades</option>${['P1','P2','P3','P4'].map(x=>`<option>${x}</option>`).join('')}</select><select class="field" id="kanbanCategory"><option value="">Todas las categorías</option>${[...new Set(all.map(x=>x.categoria))].map(x=>`<option>${esc(x)}</option>`).join('')}</select><button class="btn secondary" id="resetFilters">Restablecer</button></div></div><div id="kanbanColumns" class="kanban" style="margin-top:16px"></div>`;
 function draw(){
  const search=$('#kanbanSearch').value.toLowerCase(),tp=$('#kanbanType').value,p=$('#kanbanPriority').value,cat=$('#kanbanCategory').value;
  const list=all.filter(t=>(!search||(t.codigo+t.titulo+t.cliente+t.sede+t.enlace).toLowerCase().includes(search))&&(!tp||tp===t.tipo)&&(!p||p===t.prioridad)&&(!cat||cat===t.categoria));
  $('#kanbanColumns').innerHTML=groups.map(g=>{
   const cards=list.filter(t=>g.states.includes(t.estado));
   return `<section class="kanban-column"><div class="kanban-col-header" style="--bar:${g.color}">${g.name}<span class="tag">${cards.length}</span></div>${cards.map(t=>`<div class="kanban-card"><div style="display:flex;justify-content:space-between;align-items:center;gap:4px;flex-wrap:wrap"><a class="ticket-link" data-id="${t.id}" href="#">${esc(t.codigo)}</a>${tipoTag(t.tipo)}${priorityTag(t.prioridad)}</div><h4>${esc(t.cliente)}</h4><p>${esc(t.titulo)}</p><div class="panel-muted">◷ SLA: <b>${minutes(t.sla.restanteMin)}</b></div><div class="line ${t.sla.estado==='VENCIDO'?'red':t.sla.estado==='EN_RIESGO'?'amber':''}"><span style="width:${t.sla.consumoPct}%"></span></div><div class="card-foot"><span class="xs muted">${esc(t.tecnico)}</span><button class="btn secondary small-btn ticket-link" data-id="${t.id}">Detalle →</button></div></div>`).join('')||'<div class="empty">Sin tickets</div>'}</section>`;
  }).join('');
 }
 draw();
 ['kanbanSearch','kanbanType','kanbanPriority','kanbanCategory'].forEach(id=>$('#'+id).addEventListener('input',draw));
 $('#resetFilters').onclick=()=>{$('#kanbanSearch').value='';$('#kanbanType').value='';$('#kanbanPriority').value='';$('#kanbanCategory').value='';draw();};
}

async function users(){
 const list=await api('/api/usuarios');
 $('#main').innerHTML=renderTitle('Administración y reportes','Gestión de Usuarios y Control de Acceso (RBAC)','Administre cuentas, especialidades técnicas y estado de acceso.',`<button class="btn primary" id="toggleUserForm">＋ Nuevo usuario</button>`)+
 `<div class="grid cols3" style="margin-bottom:16px"><div class="card kpi"><div class="kpi-name">TOTAL CUENTAS</div><strong>${list.length}</strong><small>Usuarios registrados</small></div><div class="card kpi"><div class="kpi-name">CLIENTES CORPORATIVOS</div><strong>${list.filter(u=>u.rol==='CLIENTE').length}</strong><small>Clientes con acceso a portal</small></div><div class="card kpi"><div class="kpi-name">TÉCNICOS NOC</div><strong>${list.filter(u=>u.rol==='TECNICO').length}</strong><small>Operación y soporte de campo</small></div></div>
 <div class="card pad hidden" id="userFormCard" style="margin-bottom:16px"><div class="section-title"><h2>Registrar un nuevo usuario</h2><span class="tag">Acceso seguro por rol</span></div><form id="userForm" class="form-grid"><div class="form-field"><label>Nombre completo</label><input name="nombre" required minlength="4" maxlength="150"></div><div class="form-field"><label>Correo corporativo</label><input name="correo" type="email" required maxlength="150"></div><div class="form-field"><label>Contraseña inicial</label><input name="password" type="password" required minlength="8" maxlength="100"></div><div class="form-field"><label>Rol asignado</label><select name="rol"><option>CLIENTE</option><option>TECNICO</option><option>ADMINISTRADOR</option></select></div><div class="form-field"><label>Empresa / Área</label><input name="empresa" maxlength="200"></div><div class="form-field"><label>Especialidad técnica</label><input name="especialidad" list="specialtyOptions" maxlength="120" placeholder="Ej. Fibra óptica, BGP / Enrutamiento, Latencia"><datalist id="specialtyOptions">${CATEGORIES.map(c=>`<option value="${esc(c)}">`).join('')}</datalist></div><div class="submit-row full"><button class="btn secondary" type="button" id="cancelUser">Cancelar</button><button class="btn primary" type="submit">Crear usuario</button></div></form></div>
 <div class="card pad"><div class="section-title"><h2>Usuarios registrados</h2><span class="tag">Acceso basado en roles</span></div><div class="ticket-filters"><input class="field" id="usersSearch" placeholder="Buscar por nombre, correo o empresa..."><select class="field" id="userRoleFilter"><option value="">Todos los roles</option><option>CLIENTE</option><option>TECNICO</option><option>ADMINISTRADOR</option></select></div><div class="table-wrap"><table><thead><tr><th>USUARIO / NOMBRE</th><th>CORREO CORPORATIVO</th><th>EMPRESA / ESPECIALIDAD</th><th>ROL ASIGNADO</th><th>ESTADO</th><th>ACCIÓN</th></tr></thead><tbody id="usersRows"></tbody></table></div></div><div class="panel-muted" style="margin-top:16px">◈ Accesos por rol, contraseñas con hash y sesiones HTTP protegidas contra solicitudes no autorizadas.</div>`;
 function draw(){
  const q=$('#usersSearch').value.toLowerCase(),r=$('#userRoleFilter').value;
  $('#usersRows').innerHTML=list.filter(u=>(!q||(u.nombre+u.correo+u.empresa+u.especialidad).toLowerCase().includes(q))&&(!r||r===u.rol)).map(u=>`<tr><td><b>${esc(u.nombre)}</b><div class="muted tiny">ID: ${u.id}</div></td><td>${esc(u.correo)}</td><td>${esc(u.empresa||'—')}${u.especialidad?`<div class="tiny muted">Esp: ${esc(u.especialidad)}</div>`:''}</td><td><span class="tag ${u.rol==='ADMINISTRADOR'?'purple':u.rol==='TECNICO'?'':'gray'}">${esc(u.rol)}</span></td><td>${u.activo?'<span class="tag green">Activo</span>':'<span class="tag gray">Inactivo</span>'}</td><td><button class="btn ${u.activo?'secondary':'outline'} small-btn toggle-user" data-id="${u.id}" data-active="${!u.activo}" ${u.id===state.user.id?'disabled':''}>${u.activo?'Desactivar':'Activar'}</button></td></tr>`).join('');
 }
 draw();
 $('#usersSearch').oninput=draw;$('#userRoleFilter').onchange=draw;
 $('#toggleUserForm').onclick=()=>$('#userFormCard').classList.toggle('hidden');
 $('#cancelUser').onclick=()=>$('#userFormCard').classList.add('hidden');
 $('#userForm').onsubmit=async e=>{e.preventDefault();try{await api('/api/usuarios','POST',Object.fromEntries(new FormData(e.target).entries()));toast('Usuario registrado');users();}catch(err){toast(err.message,true);}};
}

async function report(){
 const q=`?periodo=${encodeURIComponent(state.reportPeriod)}&tecnico=${encodeURIComponent(state.reportTech)}`;
 const [r,techs]=await Promise.all([api('/api/reportes/sla'+q),loadTechs()]);
 const technicians=techs.map(u=>`<option value="${u.id}" ${String(u.id)===state.reportTech?'selected':''}>${esc(u.nombre)}</option>`).join('');
 const counts=Array(4).fill(0);
 r.filas.forEach(x=>{const d=new Date(x.fecha+'T12:00:00'),age=Math.floor((Date.now()-d.getTime())/86400000),idx=Math.floor(age/7);if(idx>=0&&idx<4)counts[3-idx]++;});
 const mx=Math.max(...counts,1);
 $('#main').innerHTML=renderTitle('Auditoría y calidad de red','Reporte de Cumplimiento SLA y Calidad (CSAT)','Auditoría operativa de tiempos de respuesta, resolución y satisfacción del cliente.',`<button class="btn secondary" id="exportXlsx">▤ Exportar Excel</button><button class="btn primary" id="exportPdf">▣ Descargar reporte PDF</button>`)+
 `<div class="card pad" style="margin-bottom:16px"><div class="section-title"><h2>Filtros operativos de red</h2><span class="tag">Consulta en tiempo real</span></div><div class="ticket-filters"><select id="reportPeriod" class="field"><option value="semana" ${state.reportPeriod==='semana'?'selected':''}>Últimos 7 días</option><option value="mes" ${state.reportPeriod==='mes'?'selected':''}>Últimos 30 días</option><option value="trimestre" ${state.reportPeriod==='trimestre'?'selected':''}>Últimos 90 días</option><option value="todo" ${state.reportPeriod==='todo'?'selected':''}>Todo el historial</option></select><select id="reportTech" class="field"><option value="todos">Todos los técnicos</option>${technicians}</select><button class="btn outline" id="applyReport">Aplicar filtros</button></div></div>
 <div class="grid cols4"><div class="card kpi"><div class="kpi-name">CUMPLIMIENTO GENERAL SLA</div><strong style="font-size:31px">${r.porcentaje}%</strong><span class="tag ${r.porcentaje>=95?'green':'amber'}">${r.porcentaje>=95?'Sobre la meta':'En revisión'}</span></div><div class="card kpi"><div class="kpi-name">TICKETS EN PERIODO</div><strong>${r.total}</strong><small>${r.dentro} dentro de SLA · ${r.incumplidos} vencidos</small></div><div class="card kpi success-kpi"><div class="kpi-name">DENTRO DE SLA</div><strong>${r.dentro}</strong><small>Resoluciones en el plazo</small></div><div class="card kpi"><div class="kpi-name">SATISFACCIÓN CLIENTE (CSAT)</div><strong style="font-size:31px">${r.encuestasRespondidas?r.promedioSatisfaccion+' / 5 ★':'—'}</strong><small>${r.encuestasRespondidas||0} encuesta(s) respondida(s)</small></div></div>
 <div class="grid cols2" style="margin:16px 0"><div class="card pad"><div class="section-title"><h2>Tickets de las últimas cuatro semanas</h2><small>Volumen registrado</small></div><div class="report-bars">${counts.map((c,i)=>`<div><b>${c}</b><div class="bar" style="--h:${Math.max(5,160*c/mx)}px"></div><span>Semana ${i+1}</span></div>`).join('')}</div></div><div class="card pad"><div class="section-title"><h2>Cumplimiento por severidad</h2><small>Tickets resueltos</small></div>${['P1','P2','P3','P4'].map(p=>{const x=r.prioridades.find(v=>v.prioridad===p)||{resueltos:0,cumplimiento:0};return `<div style="margin-bottom:18px"><div style="display:flex;justify-content:space-between;gap:8px;margin-bottom:7px"><span class="xs bold">${esc(priorityName[p])}</span><span class="muted xs">${x.resueltos} resueltos · ${x.cumplimiento}%</span></div><div class="line ${p==='P1'?'red':p==='P2'?'amber':p==='P3'?'':'purple'}"><span style="width:${x.cumplimiento}%"></span></div></div>`;}).join('')}</div></div>
 <div class="card pad"><div class="section-title"><h2>Desempeño, SLA y Satisfacción por Técnico NOC</h2><span class="tag">${r.resueltos} resoluciones</span></div><div class="table-wrap"><table><thead><tr><th>INGENIERO NOC</th><th>TICKETS ASIGNADOS</th><th>RESUELTOS</th><th>% CUMPLIMIENTO</th><th>SATISFACCIÓN</th><th>DESEMPEÑO</th></tr></thead><tbody>${r.tecnicos.map(x=>`<tr><td><b>${esc(x.nombre)}</b></td><td>${x.asignados}</td><td>${x.resueltos}</td><td><div class="line" style="min-width:85px"><span style="width:${x.cumplimiento}%"></span></div><b>${x.cumplimiento}%</b></td><td>${x.encuestas>0?`<span class="tag green">${x.satisfaccion} ★ (${x.encuestas})</span>`:'<span class="muted xs">Sin encuestas</span>'}</td><td><span class="tag ${x.cumplimiento>=95?'green':'amber'}">${x.cumplimiento>=95?'Cumple':'Revisar'}</span></td></tr>`).join('')||'<tr><td colspan="6" class="empty">Sin tickets en este periodo</td></tr>'}</tbody></table></div></div>`;
 $('#applyReport').onclick=()=>{state.reportPeriod=$('#reportPeriod').value;state.reportTech=$('#reportTech').value;navigate('reporte');};
 $('#exportPdf').onclick=()=>downloadReport('pdf');
 $('#exportXlsx').onclick=()=>downloadReport('xlsx');
}

function downloadReport(f){window.location.href=`/api/reportes/exportar?formato=${f}&periodo=${encodeURIComponent(state.reportPeriod)}&tecnico=${encodeURIComponent(state.reportTech)}`;toast('Generando reporte '+f.toUpperCase());}

document.addEventListener('click',e=>{
 const nav=e.target.closest('[data-page]');if(nav){e.preventDefault();navigate(nav.dataset.page);return;}
 const ticket=e.target.closest('.ticket-link');if(ticket){e.preventDefault();state.selected=Number(ticket.dataset.id);navigate('detalle');return;}
 const toggle=e.target.closest('.toggle-user');if(toggle){e.preventDefault();api(`/api/usuarios/${toggle.dataset.id}`,'PATCH',{activo:toggle.dataset.active==='true'}).then(()=>{toast('Estado de usuario actualizado');users();}).catch(err=>toast(err.message,true));}
});

const demos={cliente:{correo:'cliente@empresa.test',password:'Cliente2026!',label:'Acceso al seguimiento de incidencias y consulta de servicios corporativos.'},tecnico:{correo:'roberto@fiberlux.test',password:'Tecnico2026!',label:'Gestión de tickets asignados, diagnóstico y actualización de incidencias.'},admin:{correo:'admin@fiberlux.test',password:'Admin2026!',label:'Acceso completo a reportes, asignación, usuarios y administración.'}};
$$('[data-demo]').forEach(btn=>btn.onclick=()=>{$$('[data-demo]').forEach(x=>x.classList.remove('active'));btn.classList.add('active');const d=demos[btn.dataset.demo];$('#loginForm').elements.correo.value=d.correo;$('#loginForm').elements.password.value=d.password;$('#roleTip').textContent=d.label;});
$('#loginForm').onsubmit=async e=>{
 e.preventDefault();
 const correo=e.target.elements.correo.value.trim(),password=e.target.elements.password.value;
 if(!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(correo))return toast('Ingrese un correo corporativo válido',true);
 if(!password)return toast('Ingrese su contraseña',true);
 const submit=e.target.querySelector('button[type=submit]');submit.disabled=true;
 try{
  await api('/api/auth/login','POST',{correo,password});
  const me=await fetch('/api/me',{credentials:'same-origin'}).then(r=>r.json());
  showApp(me.data,me.csrf);toast('Sesión iniciada correctamente');
 }catch(err){toast(err.message,true);}
 finally{submit.disabled=false;}
};
$('#logoutButton').onclick=async()=>{try{await api('/api/auth/logout','POST',{});}catch{}showLogin();toast('Sesión cerrada');};
$('#menuToggle').onclick=()=>$('.sidebar').classList.toggle('open');
$('#alertsButton').onclick=async()=>{
 try{
  const n=await api('/api/notificaciones');
  if(!n.items||!n.items.length){
   toast(state.dash?.riesgo?`${state.dash.riesgo} tickets requieren atención prioritaria`:'Sin notificaciones nuevas');
   return;
  }
  const top=n.items[0];
  toast(`${n.noLeidas} notif. sin leer · ${top.titulo}: ${top.mensaje}`);
  if(n.noLeidas>0){await api('/api/notificaciones/leer','POST',{});$('#alertBubble').textContent=state.dash?.riesgo||0;}
 }catch(err){toast(err.message,true);}
};
$('#globalSearch').addEventListener('keydown',async e=>{
 if(e.key==='Enter'){
  const v=e.target.value.trim().toLowerCase();if(!v)return;
  try{const list=await loadTickets(),hit=list.find(t=>t.codigo.toLowerCase().includes(v));if(!hit)throw new Error('No se encontró un ticket visible con ese código');state.selected=hit.id;navigate('detalle');}
  catch(err){toast(err.message,true);}
 }
});
(async()=>{try{const response=await fetch('/api/me',{credentials:'same-origin'});if(response.ok){const m=await response.json();showApp(m.data,m.csrf);}else showLogin();}catch{showLogin();}})();
