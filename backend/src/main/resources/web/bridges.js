function mountBridges(root) {
  'use strict';
  const $=id=>root.querySelector('#'+id), m=window.EvoBridgeModel;
  let epoch=0,pending,cursor,page,selection,currentScope='',catalogCursor,moduleCursor,documentCursor,history=[],pageNumber=1,debounce,documentEpoch=0,layerPrefix='';
  const catalog=new Map(),modules=new Map(),documents=new Map();let aliases={};
  try { const saved=JSON.parse(localStorage.getItem('evo.bridge.names')||'{}');if(saved&&typeof saved==='object'&&!Array.isArray(saved))aliases=saved; } catch (_) { /* Browsing remains available without persistent labels. */ }
  function el(tag,text,cls){const node=document.createElement(tag);if(text!==undefined)node.textContent=text;if(cls)node.className=cls;return node;}
  function button(text,action,cls='button subtle'){const node=el('button',text,cls);node.type='button';node.addEventListener('click',action);return node;}
  function option(select,value,label){const node=el('option',label);node.value=value;select.append(node);return node;}
  const iconPaths={more:'<circle cx="5" cy="12" r="1"/><circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/>',sun:'<circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5"/>',moon:'<path d="M20 15.5A8 8 0 0 1 8.5 4 8 8 0 1 0 20 15.5Z"/>',refresh:'<path d="M20 7v5h-5M4 17v-5h5M5.6 7A7.5 7.5 0 0 1 18 5.5L20 8M4 16l2 2.5A7.5 7.5 0 0 0 18.4 17"/>',pencil:'<path d="m15 5 4 4M4 20l4-1 12-12a2.8 2.8 0 0 0-4-4L4 15Z"/>',download:'<path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4"/>',clear:'<path d="m6 6 12 12M18 6 6 18"/>',left:'<path d="m14 6-6 6 6 6"/>',right:'<path d="m10 6 6 6-6 6"/>',copy:'<rect x="8" y="8" width="12" height="12" rx="2"/><path d="M15 8V4H4v11h4"/>',info:'<circle cx="12" cy="12" r="9"/><path d="M12 11v6m0-10v1"/>',impact:'<circle cx="5" cy="12" r="2"/><circle cx="19" cy="5" r="2"/><circle cx="19" cy="19" r="2"/><path d="m7 11 10-5M7 13l10 5"/>',source:'<path d="M14 3H5v18h14V8Zm0 0v5h5M8 12h8m-8 4h6"/>',link:'<path d="m10 8 3-3a4 4 0 0 1 6 6l-3 3M8 10l-3 3a4 4 0 0 0 6 6l3-3m-6-2 8-8"/>'};
  function setIcon(node,name,label){node.replaceChildren();const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('aria-hidden','true');svg.innerHTML=iconPaths[name]||iconPaths.info;node.append(svg);node.setAttribute('aria-label',label);node.setAttribute('data-tooltip','');}
  function iconButton(name,label,action){const node=button('',action,'icon-button');setIcon(node,name,label);return node;}
  function syncTabs(){for(const tab of root.querySelectorAll('[data-section]')){const selected=$('bridge-section').value,active=tab.dataset.section===selected||(selected==='DOCUMENTS'&&tab.dataset.section==='FACTS');tab.setAttribute('aria-selected',String(active));tab.tabIndex=active?0:-1;}if(!root.querySelector('[data-section][aria-selected="true"]'))root.querySelector('[data-section]').tabIndex=0;$('bridge-nav').hidden=!currentScope||$('bridge-content').hidden;}
  function status(text,error=false){$('bridge-status').textContent=text;$('bridge-status').dataset.error=String(error);}
  function chosenName(scope=currentScope){return m.readable(aliases[scope],m.readable(catalog.get(scope)&&catalog.get(scope).name,'Saved analysis'));}
  function partName(key){return modules.has(key)?m.moduleName(modules.get(key)):'Unnamed context';}
  function partDetails(key){return modules.has(key)?m.moduleContext(modules.get(key)):'';}
  function busy(value){$('bridge-rows').setAttribute('aria-busy',String(value));$('bridge-cancel').disabled=!value;$('bridge-more').disabled=value||!cursor;$('bridge-previous').disabled=value||!history.length;}
  function begin(){const own=++epoch;if(pending)pending.abort();pending=new AbortController();if($('bridge-detail').open)$('bridge-detail').close();return own;}
  let cachedCsrfToken = '';
  async function ensureCsrfToken(force = false) {
    const liveToken = window.EvoGitHubAuth?.getCsrfToken?.();
    if (!force && liveToken) return liveToken;
    if (!force && cachedCsrfToken) return cachedCsrfToken;
    try {
      const me = await fetch('/api/v1/auth/me', { credentials: 'same-origin' });
      if (me.ok) {
        const json = await me.json();
        if (json?.data?.csrfToken) {
          cachedCsrfToken = String(json.data.csrfToken);
          return cachedCsrfToken;
        }
      }
    } catch (_) {}
    return cachedCsrfToken || '';
  }
  async function api(path,body,signal=pending&&pending.signal,_csrfRetried=false){const csrf=await ensureCsrfToken(_csrfRetried);const response=await fetch('/api/v1/bridges/'+path,{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json',...(csrf?{'X-Evo-CSRF':csrf}:{})},body:JSON.stringify(body),signal});let result=null;try{const text=await response.text();result=text?JSON.parse(text):{};}catch(_){result={};}if(response.status===403&&result?.error?.code==='CSRF_TOKEN_INVALID'&&!_csrfRetried){cachedCsrfToken='';return api(path,body,signal,true);}if(!response.ok)throw new Error((result&&result.error&&result.error.code)||'BRIDGE_STORE_UNAVAILABLE');return result;}
  function failure(error,own){if(own!==epoch)return;cursor=undefined;page=undefined;$('bridge-export').disabled=true;if(error.message==='BRIDGE_QUERIES_UNAVAILABLE'){const scopeSel=$('bridge-scope');if(scopeSel){scopeSel.replaceChildren();option(scopeSel,'','Unavailable in Workbench mode');scopeSel.disabled=true;}$('bridge-content').hidden=true;$('bridge-summary').hidden=true;$('bridge-nav').hidden=true;const msg=m.error(error.message);const card=el('div',undefined,'notice');card.style.marginTop='12px';const link=el('a','Open Architecture → Connections in Workbench','button primary');link.href='/';link.style.marginTop='10px';link.style.display='inline-flex';card.append(el('p',msg),link);$('bridge-rows').replaceChildren(card);$('bridge-content').hidden=false;busy(false);status('Standalone Bridge Store unavailable here — use Architecture → Connections.',false);return;}$('bridge-rows').replaceChildren(el('p',m.error(error.message),'empty'));busy(false);status(m.error(error.name==='AbortError'?'AbortError':error.message),true);}
  function catalogOptions(){const old=$('bridge-scope').value;$('bridge-scope').replaceChildren();option($('bridge-scope'),'','Select analysis…');let ordinal=0;for(const [scope,item] of catalog){ordinal++;const label=m.readable(aliases[scope],m.readable(item.name,'Unnamed analysis'));const node=option($('bridge-scope'),scope,label+' — saved '+ordinal+(item.revision?' · r'+m.formatCount(item.revision):'')+(item.availability==='UNAVAILABLE'?' · unavailable':''));node.disabled=item.availability==='UNAVAILABLE';}if(catalog.has(old))$('bridge-scope').value=old;}
  async function discover(more=false){const own=more?epoch:begin();status('Loading analyses…');$('bridge-refresh').disabled=true;try{const result=await api('catalog',more&&catalogCursor?{after:catalogCursor,size:5}:{size:5});if(own!==epoch)return;if(!more)catalog.clear();for(const item of result.data.items)catalog.set(item.scope,item);catalogCursor=result.data.continuation;catalogOptions();$('bridge-catalog-more').hidden=!catalogCursor;if(!catalog.size){currentScope='';$('bridge-content').hidden=true;$('bridge-summary').hidden=true;status('No published analyses in this store.');return;}const available=[...catalog.values()].filter(item=>item.availability!=='UNAVAILABLE');if(more&&currentScope){status('Analyses updated.');}else if(currentScope&&catalog.has(currentScope)){$('bridge-scope').value=currentScope;await switchScope();}else if(available.length===1){$('bridge-scope').value=available[0].scope;await switchScope();}else status('Select an analysis.');}catch(error){failure(error,own);}finally{$('bridge-refresh').disabled=false;}}
  function moduleOptions(){const old=$('bridge-partition').value;$('bridge-partition').replaceChildren();option($('bridge-partition'),'','All contexts');for(const [key,row] of modules)option($('bridge-partition'),key,m.moduleName(row)+(m.moduleContext(row)?' · '+m.moduleContext(row):''));if(modules.has(old))$('bridge-partition').value=old;$('bridge-modules-more').hidden=!moduleCursor;}
  function categoryOptions(){syncTabs();const section=$('bridge-section').value,old=$('bridge-category').value;$('bridge-category').replaceChildren();option($('bridge-category'),'','All categories');const defaultPrefix=m.native(section)?(modules.get($('bridge-partition').value)?.fields.language==='frontendarchitecture'?'F':'A'):'B';const activePrefix=layerPrefix||defaultPrefix;for(const [key,label] of Object.entries(m.categories))if(key.startsWith(activePrefix))option($('bridge-category'),key,label);$('bridge-category').disabled=['ARTIFACTS','PARTITIONS','DOCUMENTS'].includes(section);if($('bridge-layers'))$('bridge-layers').hidden=['ARTIFACTS','PARTITIONS','DOCUMENTS'].includes(section);if([...$('bridge-category').options].some(node=>node.value===old))$('bridge-category').value=old;}
  async function switchScope(){currentScope=$('bridge-scope').value;if(!currentScope){begin();$('bridge-content').hidden=true;$('bridge-summary').hidden=true;$('bridge-rename').disabled=true;status('Select an analysis.');return;}const own=begin();modules.clear();documents.clear();history=[];pageNumber=1;cursor=undefined;page=undefined;$('bridge-export').disabled=true;$('bridge-rename').disabled=false;$('bridge-summary').hidden=true;$('bridge-content').hidden=false;$('bridge-section').value='PARTITIONS';$('bridge-partition').value='';$('bridge-search').value='';$('bridge-symbol').value='';$('bridge-rows').replaceChildren(el('p','Loading contexts…','bridge-loading'));busy(true);status('Opening '+chosenName()+'…');try{const result=await api('page',{scope:currentScope,section:'PARTITIONS',size:50});if(own!==epoch)return;for(const row of result.data.items)modules.set(row.key,row);moduleCursor=result.data.continuation;moduleOptions();categoryOptions();page=result;selection={scope:currentScope,section:'PARTITIONS'};cursor=moduleCursor;render(result.data);$('bridge-export').disabled=false;status('');await documentOptions(own);}catch(error){failure(error,own);}finally{if(own===epoch)busy(false);}}
  async function moreModules(){const own=epoch;if(!moduleCursor)return;try{const result=await api('page',{scope:currentScope,section:'PARTITIONS',size:50,cursor:moduleCursor});if(own!==epoch)return;for(const row of result.data.items)modules.set(row.key,row);moduleCursor=result.data.continuation;moduleOptions();status('Contexts updated.');}catch(error){failure(error,own);}}
  async function documentOptions(own,more=false){const ticket=++documentEpoch,scope=currentScope;const partition=$('bridge-partition').value,enabled=!!partition&&(m.native($('bridge-section').value)||$('bridge-section').value==='ENDPOINTS');$('bridge-document').disabled=!enabled;if(!more){documents.clear();documentCursor=undefined;$('bridge-document').replaceChildren();option($('bridge-document'),'','All files');}$('bridge-documents-more').hidden=true;if(!enabled)return;const body={scope:currentScope,section:'DOCUMENTS',partition,size:50};if(more&&documentCursor)body.cursor=documentCursor;try{const result=await api('page',body);if(own!==epoch||ticket!==documentEpoch||scope!==currentScope||partition!==$('bridge-partition').value)return;for(const row of result.data.items){if(row.fields.role==='generated-helper')continue;if(!documents.has(row.key)){documents.set(row.key,row);option($('bridge-document'),row.key,row.key+(row.fields.role==='dependency'?' · dependency':''));}}documentCursor=result.data.continuation;$('bridge-documents-more').hidden=!documentCursor;}catch(error){if(own===epoch)status('File list unavailable. Search by name or retry.',true);}}
  function resetPaging(){history=[];pageNumber=1;cursor=undefined;}
  async function load(next=false,previous=false){if(!currentScope)return;const own=begin();let start;if(previous){start=history.pop();pageNumber--;}else if(next){start=cursor;history.push(page&&page._start);pageNumber++;}else resetPaging();
    let section=$('bridge-section').value;const partition=$('bridge-partition').value;if(partition&&['FACTS','DOCUMENTS'].includes(section)){section=m.structure(modules.get(partition));$('bridge-section').value=section;categoryOptions();}
    if(m.native(section)&&!partition){const choices=[...modules.values()].filter(row=>section==='DOCUMENTS'||row.fields.child);if(!choices.length&&modules.size===1)choices.push([...modules.values()][0]);if(choices.length===1){$('bridge-partition').value=choices[0].key;if(['FACTS','DOCUMENTS'].includes(section)){section=m.structure(choices[0]);$('bridge-section').value=section;categoryOptions();}await documentOptions(own);if(own!==epoch)return;}else{$('bridge-rows').replaceChildren(el('p','Select a context to inspect its structure.','empty'));$('bridge-count').textContent='Select a context.';status('Select a context.');busy(false);return;}}
    selection={scope:currentScope,section,partition:$('bridge-partition').value,search:$('bridge-search').value.trim(),symbol:$('bridge-symbol').value.trim(),category:$('bridge-category').disabled?'':$('bridge-category').value,document:$('bridge-document').disabled?'':$('bridge-document').value};let body;try{body=m.request(selection,start);}catch(error){status(error.message,true);busy(false);return;}
    busy(true);$('bridge-rows').replaceChildren(el('p','Loading evidence…','bridge-loading'));$('bridge-export').disabled=true;status('Loading…');try{const result=await api('page',body);if(own!==epoch)return;page=result;page._start=start;cursor=result.data.continuation;render(result.data);$('bridge-export').disabled=false;status('');}catch(error){failure(error,own);}finally{if(own===epoch)busy(false);}}
  async function chooseSection(section,partition,source){const own=begin();busy(true);$('bridge-rows').replaceChildren(el('p','Loading…','bridge-loading'));$('bridge-section').value=section;$('bridge-category').value='';$('bridge-search').value='';$('bridge-symbol').value='';if(partition!==undefined)$('bridge-partition').value=partition;if(['FACTS','DOCUMENTS'].includes(section)&&$('bridge-partition').value)$('bridge-section').value=m.structure(modules.get($('bridge-partition').value));categoryOptions();await documentOptions(own);if(own!==epoch)return;if(source&&!m.opaque(source)){if(![...$('bridge-document').options].some(item=>item.value===source))option($('bridge-document'),source,source);$('bridge-document').value=source;}await load();}
  function renderSummary(summary) {
    const node = $('bridge-summary'), stats = el('div', undefined, 'bridge-stats');
    const entries = [
      ['Contexts', summary.partitions, 'PARTITIONS'],
      ['Matched', (summary.accounting?.bindingOutcomes ?? summary.outcomes)?.BOUND, 'RELATIONS'],
      ['Endpoints', summary.endpoints, 'ENDPOINTS']
    ];
    for (const [label, value, section] of entries) {
      if (value == null) continue;
      const control = button('', () => chooseSection(section), 'bridge-stat');
      control.append(el('span', label), el('strong', m.formatCount(value)));
      stats.append(control);
    }
    const children = [stats];
    if (m.outcomeBreakdown) {
      const bd = m.outcomeBreakdown(summary);
      const sum = bd.matched + bd.pending + bd.extra;
      if (sum > 0) {
        const barWrap = el('div', undefined, 'bridge-breakdown');
        const bar = el('div', undefined, 'bridge-breakdown-bar');
        const legend = el('div', undefined, 'bridge-breakdown-legend');
        const segs = [
          ['matched', 'Matched', bd.matched, 'is-matched'],
          ['pending', summary.accounting ? 'Pending bindings' : 'Unresolved', bd.pending, 'is-pending'],
          ['extra', bd.extraLabel, bd.extra, 'is-extra']
        ];
        for (const [, lbl, count, cls] of segs) {
          if (!count) continue;
          const seg = el('span', undefined, 'bridge-breakdown-seg ' + cls);
          seg.style.flex = String(count);
          seg.title = lbl + ': ' + count.toLocaleString();
          bar.append(seg);
          const item = el('span', undefined, 'bridge-breakdown-item');
          item.append(el('i', undefined, 'bridge-breakdown-dot ' + cls), el('span', lbl + ': ' + count.toLocaleString()));
          legend.append(item);
        }
        barWrap.append(bar, legend);
        children.push(barWrap);
      }
    }
    node.replaceChildren(...children);
    node.hidden = !stats.childElementCount;
  }
  function breadcrumbs(){const nav=$('bridge-breadcrumbs');nav.replaceChildren(button(chosenName(),()=>chooseSection('PARTITIONS',''),'text-button'));if($('bridge-partition').value){nav.append(el('span','›'),button(partName($('bridge-partition').value),()=>chooseSection('FACTS',$('bridge-partition').value),'text-button'));}if($('bridge-document').value)nav.append(el('span','›'),el('span',$('bridge-document').value));}
  function pill(view) {
    const node = el('span', view.statusLabel, 'bridge-pill');
    node.hidden = ['CAPTURED'].includes(view.state) && view.kind === 'Record';
    node.dataset.tone = view.tone;
    return node;
  }
  function render(data){syncTabs();renderSummary(data.summary);breadcrumbs();const heading=selection.section==='PARTITIONS'?'Contexts':$('bridge-section').selectedOptions[0].textContent;$('bridge-results-heading').textContent=heading;const rows=$('bridge-rows');rows.replaceChildren();rows.dataset.layout=selection.section==='PARTITIONS'?'modules':'evidence';for(const row of data.items)rows.append(renderRow(row));if(!data.items.length)rows.append(el('p',cursor?'No matches in this scan. Continue to the next page or narrow the search.':'No matches. Clear filters or select another context.','empty'));$('bridge-count').textContent='Page '+pageNumber+' · '+m.formatCount(String(data.items.length))+' items'+(cursor?' · more available':' · end');}
  function renderRow(row){const f=row.fields,v=m.describe(row),item=el('article',undefined,'bridge-item'),top=el('div',undefined,'bridge-item-top');
    const proto=m.protocolKind?m.protocolKind(f.category||f.profile,f.kind||f.relation):null;
    if(v.category||proto){
      const kindRow=el('div',undefined,'bridge-kind-row');
      if(v.category)kindRow.append(el('div',v.category,'bridge-kind'));
      const badgeGroup=el('div',undefined,'bridge-badge-group');
      if(proto)badgeGroup.append(el('span',proto.label,'protocol-badge is-'+proto.id));
      if(m.categoryGroup&&(f.category||f.profile)){
        const grp=m.categoryGroup(f.category||f.profile);
        badgeGroup.append(el('span',grp.layer,'bridge-layer-badge '+grp.group));
      }
      if(badgeGroup.childElementCount)kindRow.append(badgeGroup);
      item.append(kindRow);
    }
    const heading=el('h3');heading.append(button(v.title,()=>inspect(row),'text-button bridge-title'));top.append(heading,pill(v));item.append(top);const actions=el('div',undefined,'bridge-actions');
    if(f.language){item.append(el('p',m.moduleContext(row)||'Context metadata unavailable'));if(f.child)item.append(el('div',m.formatCount(f.child.facts.rows)+' facts · '+m.formatCount(f.child.artifacts.rows)+' artifacts','bridge-module-meta'));actions.append(button('Open',()=>chooseSection('FACTS',row.key),'button subtle'));actions.append(iconButton('link','Relations',()=>chooseSection('RELATIONS',row.key)));}
    else {if(v.location)item.append(el('p',v.location));if(v.partition)item.append(el('p',partName(v.partition)));if(f.from){const flow=el('div',undefined,'bridge-flow'),from=el('div',undefined,'bridge-flow-node'),to=el('div',undefined,'bridge-flow-node is-target');from.append(el('small',partName(f.from.partition)),el('span',m.sourceName(f.from.source&&f.from.source.path)));to.append(el('small',f.state==='BOUND'?'Matched target':'Candidate target'),el('span',f.targets&&f.targets.length?f.targets.map(ref=>m.sourceName(ref.source&&ref.source.path)).join(', '):'Unresolved'));const connector=el('div',undefined,'bridge-connector');if(proto)connector.append(el('span',proto.label,'bridge-connector-proto'));const arrow=el('span','→','bridge-arrow');arrow.setAttribute('aria-hidden','true');connector.append(arrow);flow.append(from,connector,to);item.append(flow);}
      actions.append(iconButton('info','Inspect evidence',()=>inspect(row)));if(selection.section==='FACTS'&&f.status==='RESOLVED'&&['COMPONENT_USE','SFC_MODULE_REFERENCE','RESOURCE_REFERENCE'].includes(f.kind)&&!m.opaque(f.target))actions.append(iconButton('source','Open '+f.target,()=>chooseSection('FACTS',selection.partition,f.target)));else if(selection.section==='FACTS'&&v.source)actions.append(iconButton('source','Filter to this file',()=>chooseSection('FACTS',selection.partition,v.source)));const ref=m.impactReference(row);if(ref)actions.append(iconButton('impact','Potential impact',()=>impact(ref)));}
    item.append(actions);return item;}
  function field(list,label,value){const block=el('div',undefined,'data-field');block.append(el('dt',label),el('dd',value));list.append(block);}
  function inspect(row){const f=row.fields,v=m.describe(row),body=$('bridge-detail-body');body.replaceChildren();$('bridge-detail-heading').textContent=v.title;body.append(pill(v));const fields=el('dl',undefined,'data-fields');field(fields,'Kind',v.category||v.kind);field(fields,'Context',f.language?m.moduleName(row):partName(v.partition||selection.partition));field(fields,'Source',v.location||'Context-level record; no source location recorded.');if(v.source)field(fields,'Location',v.precision);body.append(fields);
    const references=[...(f.supports||[]),...[f.from,...(f.targets||[])].filter(Boolean).map(ref=>ref.source).filter(Boolean)];if(v.source)references.unshift({path:v.source});if(references.length){body.append(el('h3','Sources'));const list=el('ul',undefined,'bridge-evidence-list'),seen=new Set();for(const ref of references){if(!ref.path||seen.has(ref.path))continue;seen.add(ref.path);const li=el('li');li.append(el('strong',m.sourceName(ref.path)),el('small',ref.precision==='DOCUMENT_SUPPORT'?'Document-level support.':'Captured source path.'));list.append(li);}body.append(list);}
    if(f.evidence&&f.evidence.length){body.append(el('h3','Evidence'));const list=el('ul',undefined,'bridge-evidence-list');let number=0;for(const evidence of f.evidence.slice(0,20)){number++;const li=el('li',m.evidenceLabel(evidence,row,[...modules.values()],[...documents.values()],number));list.append(li);}body.append(list);}
    $('bridge-detail').showModal();}
  async function impact(ref){const own=epoch;status('Loading impact paths…');try{const result=await api('topology',{scope:currentScope,target:ref.identity,depth:3,nodes:20,scanBudget:1000});if(own!==epoch)return;const topology=result.data,data=topology.impact,body=$('bridge-detail-body');body.replaceChildren();$('bridge-detail-heading').textContent='Potential impact';body.append(el('p','Target: '+m.sourceName(ref.source&&ref.source.path)+'. Structural / contract dependencies; runtime breakage is not proven.','bridge-inspector-intro'));body.append(el('p',topology.boundaries.length+' boundary crossings · '+topology.cycles.length+' cycles in scanned paths','bridge-inspector-intro'));for(const cycle of topology.cycles)body.append(el('p',({DECLARED_STRUCTURAL_CYCLE:'Declared structural cycle',POTENTIAL_CYCLE:'Potential cycle',INFEASIBLE:'Incompatible conditions'})[cycle.classification]+' · '+cycle.relations.length+' hops','bridge-bounds'));const evidence=new Map((data.evidence||[]).map(row=>[row.key,row]));if(!data.paths.length)body.append(el('p','No paths to display.','empty'));for(const path of data.paths){const list=el('ol',undefined,'dependency-path');for(let i=0;i<path.relations.length;i++){const row=evidence.get(path.relations[i]),li=el('li',row?m.describe(row).title:'Recorded relation — source unavailable');li.append(el('small',' · '+(m.describe({fields:{state:path.states[i]}}).statusLabel)));list.append(li);}body.append(list);}$('bridge-detail').showModal();status('');}catch(error){failure(error,own);}}
  $('bridge-scope').addEventListener('change',switchScope);$('bridge-refresh').addEventListener('click',()=>discover());$('bridge-catalog-more').addEventListener('click',()=>discover(true));$('bridge-modules-more').addEventListener('click',moreModules);$('bridge-documents-more').addEventListener('click',()=>documentOptions(epoch,true));
  $('bridge-form').addEventListener('submit',event=>{event.preventDefault();clearTimeout(debounce);load();});$('bridge-section').addEventListener('change',async()=>{const own=epoch;$('bridge-category').value='';categoryOptions();await documentOptions(own);if(own===epoch)load();});$('bridge-partition').addEventListener('change',async()=>{const own=epoch;await documentOptions(own);if(own===epoch)load();});$('bridge-document').addEventListener('change',()=>load());$('bridge-category').addEventListener('change',()=>load());$('bridge-search').addEventListener('input',()=>{clearTimeout(debounce);debounce=setTimeout(()=>load(),300);});
  for(const chip of root.querySelectorAll('[data-layer-prefix]')){
    chip.addEventListener('click',()=>{
      layerPrefix=chip.dataset.layerPrefix||'';
      for(const b of root.querySelectorAll('[data-layer-prefix]'))b.classList.toggle('active',b===chip);
      $('bridge-category').value='';
      categoryOptions();
      const advanced=root.querySelector('.bridge-advanced');
      if(advanced&&layerPrefix)advanced.open=true;
    });
  }
  document.addEventListener('keydown',event=>{
    if(root!==document&&(!root.isConnected||root.hidden||root.closest('[hidden]')))return;
    if((event.key==='/'||(event.key==='k'&&(event.metaKey||event.ctrlKey)))&&!['INPUT','SELECT','TEXTAREA'].includes(document.activeElement?.tagName)&&!$('bridge-detail').open&&!$('bridge-name-dialog').open){
      const input=$('bridge-search');
      if(input&&!$('bridge-content').hidden){event.preventDefault();input.focus();input.select();}
    }
  });
  $('bridge-reset').addEventListener('click',()=>{$('bridge-search').value='';$('bridge-document').value='';$('bridge-symbol').value='';$('bridge-category').value='';layerPrefix='';for(const b of root.querySelectorAll('[data-layer-prefix]'))b.classList.toggle('active',b.dataset.layerPrefix==='');categoryOptions();load();});$('bridge-more').addEventListener('click',()=>load(true));$('bridge-previous').addEventListener('click',()=>load(false,true));$('bridge-cancel').addEventListener('click',()=>{if(pending)pending.abort();});$('bridge-close').addEventListener('click',()=>$('bridge-detail').close());
  $('bridge-rename').addEventListener('click',()=>{$('bridge-name').value=chosenName();$('bridge-name-dialog').showModal();});$('bridge-name-close').addEventListener('click',()=>$('bridge-name-dialog').close());$('bridge-name-form').addEventListener('submit',event=>{event.preventDefault();const name=$('bridge-name').value.trim();if(!name)return;aliases[currentScope]=name;try{localStorage.setItem('evo.bridge.names',JSON.stringify(aliases));status('Renamed.');}catch(_){status('Renamed for this session; browser storage is unavailable.');}catalogOptions();$('bridge-scope').value=currentScope;breadcrumbs();$('bridge-name-dialog').close();});
  function applyTheme(theme){document.documentElement.dataset.theme=theme;const dark=theme==='dark';setIcon($('bridge-theme'),dark?'sun':'moon',dark?'Switch to light theme':'Switch to dark theme');try{localStorage.setItem('evo_theme',theme);}catch(_){}}
  $('bridge-export').addEventListener('click',()=>{if(!page)return;const data={apiVersion:page.apiVersion,resultIdentity:page.resultIdentity,data:page.data};const url=URL.createObjectURL(new Blob([JSON.stringify(data,null,2)],{type:'application/json'}));const link=el('a');link.href=url;link.download='architecture-evidence-page.json';link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);});
  $('bridge-theme')?.addEventListener('click',()=>applyTheme(document.documentElement.dataset.theme==='dark'?'light':'dark'));
  for(const [id,name,label] of [['bridge-rename','pencil','Rename analysis'],['bridge-refresh','refresh','Refresh analyses'],['bridge-more-views','more','More views'],['bridge-export','download','Export page'],['bridge-reset','clear','Clear filters'],['bridge-previous','left','Previous page'],['bridge-more','right','Next page'],['bridge-close','clear','Close evidence'],['bridge-name-close','clear','Close rename']])setIcon($(id),name,label);
  let savedTheme='dark';try{savedTheme=localStorage.getItem('evo_theme')==='light'?'light':'dark';}catch(_){}if($('bridge-theme'))applyTheme(savedTheme);
  const tabs=[...root.querySelectorAll('[data-section]')];for(const tab of tabs){tab.addEventListener('click',()=>chooseSection(tab.dataset.section));tab.addEventListener('keydown',event=>{if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return;event.preventDefault();const index=event.key==='Home'?0:event.key==='End'?tabs.length-1:(tabs.indexOf(tab)+(event.key==='ArrowRight'?1:-1)+tabs.length)%tabs.length;tabs[index].focus();chooseSection(tabs[index].dataset.section);});}
  for(const item of root.querySelectorAll('[data-extra-section]'))item.addEventListener('click',()=>{$('bridge-more-menu').open=false;chooseSection(item.dataset.extraSection);});
  categoryOptions();discover();
}
window.mountEvoBridges = mountBridges;
if (document.body.classList.contains('bridge-page')) mountBridges(document);
