'use strict';
const $ = selector => document.querySelector(selector);
const display = $('#screen'), film = $('#film'), sheet = $('#sheet');
const icon = name => `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${icons[name]}</svg>`;
const logo = '<div class="yt"><i></i><strong>YouTube</strong></div>';
const button = (action,label,cls='',title='') =>
  `<button type="button" data-action="${action}" class="${cls}" ${title ? `aria-label="${title}" title="${title}"` : ''}>${label}</button>`;
const key = (action,name,title) => button(action,icon(name),'',title);
const remote = actions => actions.map(args => key(...args)).join('');
const time = t => Math.floor(t/60)+':'+String(Math.floor(t%60)).padStart(2,'0');
const clock = () => new Date().toTimeString().slice(0,5);
const keepIn = (i,n) => Math.max(0,Math.min(i,n-1));
const wrap = (i,n) => (i+n)%n;
const pos = v => Math.round(100*v.position/v.duration);
const isLive = v => !v.duration;
const fresh = (page,zone,col=0) => ({page, zone, col, row:0, tab:0, menu:1, query:'', category:'首页'});
let channel=0, favoriteOnly=false, powered=true, muted=false, volume=36;
let s=fresh('quick','cards'), stack=[], popup=null, toastTimer, hideTimer;
let speed=1, quality='自动', captions=false, lastView='';
const playing = () => videos[s.video];
const currentChannels = () => channels.filter(c => !favoriteOnly || favorites.has(c.id));
const pageName = () => s.author || s.category;
const homeRows = () => rowsFor(pageName(),s.query);
const channelTabs = () => ['全部','收藏','节目表','设置'];
const relatedTabs = ['相关推荐','同一作者','播放队列'];
function cardIds() {
  if(s.page==='quick') return shelves[quickTabs[s.tab]];
  if(s.page==='player') {
    if(s.tab===2) return queue;
    const source = s.tab===1 ? byAuthor(playing().author) : [...shelves['为你推荐'],...shelves['继续观看']];
    return [...new Set(source)].filter(id=>id!==s.video);
  }
  return homeRows()[s.row]?.[1] || [];
}
function notify(message) {
  clearTimeout(toastTimer);
  $('#toast').textContent=message;
  toastTimer=setTimeout(()=>$('#toast').textContent='',1700);
}
function setBackground(image, animate) {
  if(film.dataset.image!==image){
    film.style.backgroundImage=`url("media/${image}.jpg")`;
    film.dataset.image=image;
  }
  film.classList.toggle('moving',animate && powered);
  film.style.animationPlayState=s.paused?'paused':'running';
}
function station(){
  return `<div class="station"><span class="live">直播</span>${channels[channel].name}<time>${clock()}</time></div>`;
}
function track(items, selected, isChannels=false, home=false) {
  if(!items.length) return '<div class="empty">暂无内容</div>';
  const start=Math.max(0,selected-3);
  const width=home?21.9:23;
  return `<div class="track" style="transform:translateX(-${start*width}cqw)">`+
    items.map((item,i)=>{
      const v=isChannels?item:videos[item];
      const label=isChannels?v.name:v.title;
      const detail=isChannels?v.title:v.author;
      const badge=isChannels?(v.id===channel?'正在播放':String(v.id+1).padStart(2,'0')):v.duration?time(v.duration):'直播';
      const bar=v.position && v.duration?`<span class="bar"><i style="width:${pos(v)}%"></i></span>`:'';
      return button(isChannels?'tune-'+v.id:'video-'+v.id,
        `<span class="thumb"><img src="media/${v.image}.jpg" alt=""><small class="${badge==='直播'?'broadcast':''}">${badge}</small>${bar}</span><b>${label}</b><em>${detail}</em>`,
        'card'+(selected===i?' focus':''),label);
    }).join('')+'</div>';
}
function tabs(names) {
  return '<div class="tabs">'+names.map((name,i)=>button('tab-'+i,name,
    s.zone==='tabs' && s.cursor===i?'on':s.tab===i?'chosen':'')).join('')+'</div>';
}
function renderDeck() {
  const tv=s.page==='channels', related=s.page==='player';
  const end=tv ? button('guide',icon('grid-2x2')+'节目表',highlight(2))+
    button('menu',icon('settings'),'round '+highlight(3),'设置') :
    button('search',icon('search'),'round '+highlight(3),'搜索')+
    button('home','进入首页'+icon('chevron-right'),highlight(4));
  const head=related?tabs(relatedTabs): tv?
    '<b>OTV</b>'+tabs(channelTabs().slice(0,2)):logo+tabs(quickTabs.slice(0,3));
  const list=tv?currentChannels():cardIds();
  return `<div class="shade"></div><article class="deck ${tv?'channelDeck':''}">
    <div class="row">${head}<div class="end">${related?'':end}</div></div>
    ${list.length?track(list,s.zone==='cards'?s.col:-1,tv):'<p>暂无内容，按上键选择其他分类</p>'}
    ${tv?button('quick',icon('chevron-down')+logo+'快捷预览','downlink'):''}
    </article>`;
}
function highlight(i){return s.zone==='tabs' && s.cursor===i?'on':'';}
function renderHome(){
  const expanded=s.zone==='rail', search=pageName()==='搜索';
  const side=navigation.map(([symbol,name],i)=>button('nav-'+i,icon(symbol)+'<span>'+name+'</span>',
    expanded && s.menu===i?'on':s.category===name?'chosen':'',name)).join('');
  const rows=homeRows();
  const top=search?'<input type="search" maxlength="80" aria-label="搜索视频或作者" placeholder="搜索视频或作者">':
    '<h2>'+pageName()+'</h2>';
  const body=rows.slice(s.row,s.row+3).map(([label,items],index)=>
    `<div class="shelf" data-row="${s.row+index}"><h3>${label}</h3>${items.length?
      track(items,index===0 && s.zone==='cards'?s.col:-1,false,true):
      '<p class="empty">'+(search?'没有匹配的视频，试试「京都」或「山」':'暂无内容，长按视频卡片可以添加')+'</p>'}</div>`).join('');
  return `<article class="browse"><div class="rail ${expanded?'expanded':''}">${logo}${side}</div>
    <div class="content"><div class="row">${top}<time>${clock()}</time></div>
    <div id="results">${body||'<p class="empty">暂时没有订阅</p>'}</div></div></article>`;
}
function renderPlayer(){
  if(s.zone==='cards'||s.zone==='tabs') return renderDeck();
  const video=playing(), pause=icon(s.paused?'play':'pause');
  const sub=captions?'<div class="subtitles"><span>「'+video.title+'」</span></div>':'';
  if(s.zone==='film') return sub;
  const seek=isLive(video)?'<span class="live">直播</span>':
    `<div class="seek"><span id="elapsed">${time(video.position)}</span><input type="range" aria-label="播放进度" min="0" max="${video.duration}" value="${Math.floor(video.position)}"><span>${time(video.duration)}</span></div>`;
  const controls=[['prev',icon('skip-back'),'上一个'],['pause',pause,s.paused?'继续':'暂停'],['next',icon('skip-forward'),'下一个'],['menu',icon('settings'),'播放设置']];
  return `<article>${sub}<div class="darken"></div><div class="playerTitle">${video.title}<small>${video.author}　·　${quality}　${speed}× ${captions?'　字幕开启':''}</small></div>
    ${s.paused?'<div class="paused">'+pause+'</div>':''}
    <div class="controls">${seek}<div class="row">${controls.map(([action,label,title],i)=>
      button(action,label,'round glass '+(i===1?'big ':'')+(i===3?'secondary ':'')+(i===s.control?'on':''),title)).join('')}</div></div></article>`;
}
function hints(){
  if(popup) return [['↑ ↓','选择'],['Enter','确认'],['Esc','关闭']];
  switch(s.page){
    case 'live': return [['↑ ↓','换台'],['Enter','频道栏'],['→','节目表'],['←','节目信息']];
    case 'channels':return [['← →','浏览频道'],['Enter','切台'],['↓','YouTube'],['Esc','返回']];
    case 'quick':return [['← →','选择视频'],['Enter','播放'],['↑','切换分类'],['↓','进入首页'],['Esc','返回']];
    case 'home':return [['← ↑ ↓ →','移动'],['Enter','确认'],['长按 OK','更多'],['Esc','返回']];
    case 'player':return ['tabs','cards'].includes(s.zone)?[['← →','选择'],['Enter','播放'],['↑','切换分类'],['Esc','收起']]:
      [['← →','快退 / 快进'],['Enter','播放 / 暂停'],['↓','相关推荐'],['Esc','返回']];
  }
}
function render(){
  const player=s.page==='player';
  setBackground(player?playing().image:channels[channel].image,s.page!=='home');
  display.classList.toggle('change',lastView!==s.page);
  lastView=s.page;
  if(!powered) display.innerHTML='<div class="off">'+key('power','power','开机')+'</div>';
  else if(player) display.innerHTML=renderPlayer();
  else if(s.page==='home') display.innerHTML=renderHome();
  else display.innerHTML=station()+(s.page==='live'?
    `<article><div class="shade"></div><div class="tvtitle">${channels[channel].title}<small>${channels[channel].name}　·　正在播出</small></div></article>`:renderDeck());
  const input=display.querySelector('input[type=search]');
  if(input){
    input.value=s.query;
    if(s.zone==='input') input.focus({preventScroll:true});
  }
  sheet.innerHTML=popup?`<div class="dialog"><h3>${popup.title}</h3>${popup.items.map(([label],i)=>
    button('choose-'+i,label,popup.index===i?'on':'')).join('')}</div>`:'';
  document.querySelectorAll('nav button').forEach(b=>b.classList.toggle('active',b.dataset.action==='jump-'+s.page));
  $('#hints').innerHTML=hints().map(([keys,label])=>'<span class="hint">'+
    (keys.startsWith('长按')?[keys]:keys.split(' ')).map(k=>'<kbd>'+k+'</kbd>').join('')+label+'</span>').join('');
}

// History holds focus and browsing state. Replacing a playing video never adds an extra Back step.
function go(next){stack.push(s);s=next;}
function jump(page) {
  powered=true;
  popup=null;
  stack=[];
  s=fresh('live','film');
  if(page==='live') return;
  openChannels();
  if(page==='channels') return;
  go(fresh('quick','cards'));
  if(page==='home') openHome();
  if(page==='player') play(0);
}
function openChannels(){
  const index=currentChannels().findIndex(c=>c.id===channel);
  go({...fresh('channels','cards',Math.max(index,0)),tab:+favoriteOnly});
}
function openHome(index=1){
  if(s.page!=='home') go(fresh('home','cards'));
  if(index===navigation.length-1) return jump('live');
  s={...fresh('home',index===0?'input':'cards'),category:navigation[index][1],menu:index};
}
function back() {
  if(popup){popup=null;return;}
  if(s.page==='player' && s.zone!=='film'){
    s.zone='film';s.control=1;s.selectControls=false;return;
  }
  if(s.page==='home'){
    if(s.zone==='rail'){s.zone='cards';return;}
    if(s.author){s=stack.pop();return;}
    if(s.category!=='首页') return openHome();
    return jump('live');
  }
  if(stack.length) s=stack.pop();
  else if(s.page!=='live') jump('live');
  else notify('已经回到电视直播');
}
function play(id){
  if(id===undefined) return;
  const v=videos[id];
  if(v.position>=v.duration) v.position=0;
  const existing=historyIds.indexOf(id);
  if(existing>=0)historyIds.splice(existing,1);
  historyIds.unshift(id);
  const next={...fresh('player','controls'),video:id,control:1,paused:false};
  if(s.page==='player') s=next;
  else go(next);
  autoHide();
}
function autoHide(){
  clearTimeout(hideTimer);
  hideTimer=setTimeout(()=>{
    if(s.page==='player' && s.zone==='controls' && !s.paused && !popup){
      s.zone='film';s.control=1;s.selectControls=false;render();
    }
  },3500);
}
function seekBy(delta){
  if(isLive(playing())) return notify('正在直播，无法快进或快退');
  const v=playing();
  v.position=keepIn(v.position+delta,v.duration+1);
  s.zone='controls';s.control=1;autoHide();
  notify((delta>0?'+':'')+delta+' 秒');
}
function tune(id){
  channel=id;
  jump('live');
}
function selectTab(i){
  if(s.page==='quick' && i>=3) return openHome(i===3?0:1);
  if(s.page==='channels'){
    if(i===2) return guide();
    if(i===3) return settings();
    favoriteOnly=!!i;
  }
  s.tab=i;s.col=0;s.zone='cards';
}
function dialog(title,items,index=0){popup={title,items,index};}
function guide(){
  dialog('正在播出',channels.slice(0,8).map(c=>[c.name+'　'+c.title,()=>tune(c.id)]),Math.min(channel,7));
}
function toggle(list,id,label){
  const i=list.indexOf(id);
  if(i<0)list.push(id);else list.splice(i,1);
  notify((i<0?'已加入':'已移出')+label);
  if(s.zone==='cards') s.col=keepIn(s.col,cardIds().length);
}
function more(id) {
  if(id===undefined)return;
  const v=videos[id];
  const option=(list,label)=>[(list.includes(id)?'移出':'加入')+label,()=>toggle(list,id,label)];
  const items=[
    ['从头播放',()=>{v.position=0;play(id);}],
    option(queue,'播放队列'),option(later,'稍后观看'),option(saved,'我的收藏'),
    ['查看作者主页',()=>go({...fresh('home','cards'),author:v.author})],
    [(followed.has(v.author)?'取消订阅':'订阅')+' · '+v.author,()=>{
      if(followed.has(v.author))followed.delete(v.author);else followed.add(v.author);
      notify(followed.has(v.author)?'已订阅':'已取消订阅');
      if(s.page==='home')s.row=keepIn(s.row,homeRows().length);
    }]
  ];
  if(isLive(v))items.push(['添加到电视频道',()=>{
    if(channels.some(c=>c.image===v.image))return notify('已在电视频道中');
    channels.push({id:channels.length,name:v.author,title:v.title,image:v.image});
    notify('已添加到电视频道');
  }]);
  dialog(v.title,items);
}
function settings(){
  if(s.page==='player'){
    const choose=(label,values,current,apply)=>dialog(label,values.map(v=>[String(v),()=>{
      apply(v);notify(label+' · '+v);autoHide();
    }]),values.indexOf(current));
    dialog('播放设置',[
      ['画质　'+quality,()=>choose('画质',['自动','1080p','720p','480p'],quality,v=>quality=v)],
      ['播放速度　'+speed+'×',()=>choose('播放速度',[.5,1,1.25,1.5,2],speed,v=>speed=v)],
      ['字幕　'+(captions?'开启':'关闭'),()=>{captions=!captions;notify(captions?'字幕已开启':'字幕已关闭');}],
      ['视频选项',()=>more(s.video)],['返回电视',()=>jump('live')]
    ]);
  } else if(s.page==='home'||s.page==='quick') more(cardIds()[s.col]);
  else {
    const id=s.page==='channels'?currentChannels()[s.col]?.id??channel:channel;
    dialog('电视选项',[
      [(favorites.has(id)?'取消收藏':'收藏')+' · '+channels[id].name,()=>{
        if(favorites.has(id))favorites.delete(id);else favorites.add(id);
        s.col=keepIn(s.col,currentChannels().length);notify('频道收藏已更新');
      }],
      ['节目表',guide],['YouTube 首页',()=>openHome()]
    ]);
  }
}
function moveHome(key,dx,dy){
  if(s.zone==='rail'){
    s.menu=keepIn(s.menu+dy,navigation.length);
    if(key==='ok'||dx>0) openHome(s.menu);
    return;
  }
  if(s.zone==='input'){
    if(dy>0||key==='ok') s.zone='cards';
    else if(dx<0 && !s.query) s.zone='rail';
    return;
  }
  if(dx<0 && !s.col){s.zone='rail';s.menu=Math.max(0,navigation.findIndex(n=>n[1]===s.category));return;}
  if(dy<0 && !s.row && s.category==='搜索'){s.zone='input';return;}
  if(key==='ok')return play(cardIds()[s.col]);
  s.row=keepIn(s.row+dy,homeRows().length);
  s.col=keepIn(s.col+dx,cardIds().length);
}
function moveDeck(key,dx,dy){
  const tv=s.page==='channels';
  if(s.zone==='tabs'){
    const count=tv?4:s.page==='quick'?5:3;
    s.cursor=keepIn(s.cursor+dx,count);
    if(dy>0)s.zone='cards';
    if(dy<0)back();
    if(key==='ok')selectTab(s.cursor);
    return;
  }
  if(dy<0){s.zone='tabs';s.cursor=s.tab;return;}
  if(dy>0){
    if(tv)go(fresh('quick','cards'));
    else if(s.page==='quick')openHome();
    return;
  }
  const items=tv?currentChannels():cardIds();
  s.col=keepIn(s.col+dx,items.length);
  if(key==='ok' && items.length)tv?tune(items[s.col].id):play(items[s.col]);
}
function movePlayer(key,dx,dy){
  if(dy>0){s.zone='cards';s.tab=0;s.col=0;return;}
  if(dy<0){s.zone='controls';s.control=1;autoHide();return;}
  if(dx){
    if(s.selectControls){s.control=keepIn(s.control+dx,4);autoHide();}
    else seekBy(dx*10);
  }
  if(key==='ok')handle(['prev','pause','next','menu'][s.control]);
}
function move(key){
  const dx=(key==='right')-(key==='left'),dy=(key==='down')-(key==='up');
  if(s.page==='live'){
    if(dy)tune(wrap(channel-dy,channels.length));
    if(dx>0)guide();
    if(dx<0)notify(channels[channel].name+' · '+channels[channel].title);
    if(key==='ok')openChannels();
  } else if(s.page==='home')moveHome(key,dx,dy);
  else if(s.page==='player' && ['film','controls'].includes(s.zone)){
    if(key==='up')s.selectControls=true;
    movePlayer(key,dx,dy);
  } else moveDeck(key,dx,dy);
}

function fullScreen(){
  if(document.fullscreenElement) return document.exitFullscreen();
  if(document.body.classList.toggle('full')){
    document.documentElement.requestFullscreen?.().catch(()=>{});
    notify('按 F 或双击画面退出全屏');
  }
}
function handle(action,element) {
  const [cmd,value]=action.split('-'), i=Number(value);
  if(cmd==='full')return fullScreen();
  if(cmd==='power'){powered=!powered;popup=null;notify('');}
  else if(cmd==='jump'||cmd==='reset'){jump(value||'quick');notify('');}
  else if(!powered)return;
  else if(cmd==='television'){jump('live');}
  else if(cmd==='back'){back();if(s.page==='player')autoHide();}
  else if(['volumeUp','volumeDown','mute'].includes(cmd)){
    if(cmd==='mute')muted=!muted;
    else{volume=keepIn(volume+(cmd==='volumeUp'?4:-4),101);muted=false;}
    return notify(muted?'已静音':'音量　'+volume);
  }else if(popup){
    if(cmd==='up'||cmd==='down')popup.index=keepIn(popup.index+(cmd==='up'?-1:1),popup.items.length);
    if(cmd==='choose'||cmd==='ok'){
      const fn=popup.items[cmd==='choose'?i:popup.index][1];
      popup=null;fn();
      if(!popup && s.page==='player')autoHide();
    }
  }else switch(cmd){
    case 'long':
      if(['quick','home','player'].includes(s.page)&&s.zone==='cards')more(cardIds()[s.col]);
      else settings();
      break;
    case 'menu':settings();break;
    case 'guide':guide();break;
    case 'quick':go(fresh('quick','cards'));break;
    case 'search':openHome(0);break;
    case 'home':openHome();break;
    case 'nav':openHome(i);break;
    case 'tab':selectTab(i);break;
    case 'tune':tune(i);break;
    case 'video':
    case 'context':{
      const row=element?.closest('[data-row]');
      if(row)s.row=Number(row.dataset.row);
      s.zone='cards';s.col=Math.max(0,cardIds().indexOf(i));
      cmd==='video'?play(i):more(i);break;
    }
    case 'pause':
      if(s.page==='player'){
        if(s.paused && playing().position>=playing().duration)playing().position=0;
        s.paused=!s.paused;s.zone='controls';s.control=1;s.selectControls=false;autoHide();
      }else move('ok');
      break;
    case 'prev':
    case 'next':{
      const list=queue.includes(s.video)?queue:allIds;
      play(list[wrap(list.indexOf(s.video)+(cmd==='next'?1:-1),list.length)]);
      break;
    }
    default:move(cmd);
  }
  render();
}
$('nav').innerHTML=Object.entries(scenes).map(([id,label])=>button('jump-'+id,label)).join('');
$('.tools').innerHTML=key('reset','rotate-ccw','回到初始场景')+key('full','maximize','全屏体验 (F)');
$('aside').innerHTML=`<div class="keys topkeys">${key('power','power','开关电视')}${key('television','tv','返回电视直播')}</div>
  <div class="ring">${remote([['up','chevron-up','上'],['left','chevron-left','左'],['right','chevron-right','右'],['down','chevron-down','下']])}
  ${button('ok','OK','ok','确认，长按查看更多操作')}</div>
  <div class="keys">${remote([['back','undo-2','返回，长按回到电视'],['home','house','YouTube 首页'],['menu','menu','菜单']])}</div>
  <div class="keys"><div class="rocker">${key('volumeDown','minus','降低音量')}${key('volumeUp','plus','提高音量')}</div>${key('mute','volume-x','静音')}</div>
  <strong>OTV</strong>`;
const keys={ArrowLeft:'left',ArrowRight:'right',ArrowDown:'down',ArrowUp:'up',Enter:'ok',' ':'pause',Escape:'back',Backspace:'back',m:'menu',f:'full',Home:'home'};
let hold=null;
function clearHold(){
  if(!hold)return;
  clearTimeout(hold.timer);hold=null;
}
function startHold(action,el){
  clearHold();
  hold={action,el,triggered:false,timer:setTimeout(()=>{
    hold.triggered=true;
    handle(action==='back'?'television':action.startsWith('video-')?'context-'+action.split('-')[1]:'long',el);
  },570)};
}
function flash(action,pressed){
  document.querySelector(`aside [data-action="${action}"]`)?.classList.toggle('pressed',pressed);
}
document.addEventListener('keydown',e=>{
  if(e.ctrlKey||e.altKey||e.metaKey||e.isComposing)return;
  const action=keys[e.key];
  if(!action)return;
  if(e.target.type==='search'&&!['ArrowDown','Escape','Enter'].includes(e.key))return;
  e.preventDefault();
  if(e.repeat&&!['left','right','up','down'].includes(action))return;
  flash(action,true);
  if(action==='ok'||action==='back')startHold(action);
  else handle(action);
});
document.addEventListener('keyup',e=>{
  const action=keys[e.key];
  if(!action)return;
  flash(action,false);
  if(hold && !hold.el && action===hold.action){
    if(!hold.triggered)handle(action);
    clearHold();
  }
});
window.addEventListener('blur',()=>{
  clearHold();document.querySelectorAll('.pressed').forEach(el=>el.classList.remove('pressed'));
});
document.addEventListener('pointerdown',e=>{
  const el=e.target.closest('button');
  if(!el||e.button!==0)return;
  const action=el.dataset.action;
  if(action==='ok'||action==='back'||action.startsWith('video-'))startHold(action,el);
});
document.addEventListener('pointerup',()=>{if(hold?.el)clearTimeout(hold.timer);});
document.addEventListener('pointercancel',clearHold);
document.addEventListener('click',e=>{
  const el=e.target.closest('button');
  const skip=hold?.triggered;
  clearHold();
  if(skip)return;
  if(el){el.blur();handle(el.dataset.action,el);}
  else if(e.target===sheet)handle('back');
  else if(e.target===display && s.page==='live')handle('ok');
  else if(display.contains(e.target) && s.page==='player' && ['film','controls'].includes(s.zone) && !e.target.closest('.controls'))handle('pause');
});
document.addEventListener('contextmenu',e=>{
  const el=e.target.closest('[data-action^=video-]');
  if(!el)return;
  e.preventDefault();
  if(!hold?.triggered)handle(el.dataset.action.replace('video','context'),el);
});
display.addEventListener('input',e=>{
  if(e.target.type==='search'){
    s.query=e.target.value;s.row=s.col=0;
    const temp=document.createElement('div');
    temp.innerHTML=renderHome();
    $('#results').replaceChildren(...temp.querySelector('#results').childNodes);
  }else if(e.target.type==='range'){
    playing().position=Number(e.target.value);
    $('#elapsed').textContent=time(playing().position);
    autoHide();
  }
});
$('#tv').addEventListener('dblclick',e=>{
  if(!e.target.closest('button,input')&&document.body.classList.contains('full'))fullScreen();
});
document.addEventListener('fullscreenchange',()=>document.body.classList.toggle('full',!!document.fullscreenElement));
setInterval(()=>{
  const t=display.querySelector('time');
  if(t)t.textContent=clock();
  if(!powered||s.page!=='player'||s.paused||isLive(playing()))return;
  const v=playing();
  v.position=Math.min(v.duration,v.position+speed);
  if($('#elapsed')){
    $('#elapsed').textContent=time(v.position);
    display.querySelector('input[type=range]').value=v.position;
  }
  if(v.position>=v.duration){
    const index=queue.indexOf(v.id);
    if(index>=0 && queue[index+1]!==undefined)play(queue[index+1]);
    else {v.position=0;s.paused=true;s.zone='cards';s.tab=0;s.col=0;}
    render();
  }
},1000);
jump('quick');
render();

// A horizontal swipe moves through a shelf on small touch screens.
let swipe;
display.addEventListener('touchstart',e=>{
  const card=e.target.closest('.track');
  if(!card || e.touches.length!==1){swipe=null;return;}
  const row=card.closest('[data-row]');
  swipe={x:e.touches[0].clientX,y:e.touches[0].clientY,row:row?Number(row.dataset.row):0};
},{passive:true});
display.addEventListener('touchend',e=>{
  if(!swipe||popup)return;
  const delta=e.changedTouches[0].clientX-swipe.x;
  const vertical=e.changedTouches[0].clientY-swipe.y;
  if(Math.abs(delta)>Math.max(25,Math.abs(vertical)*1.5)){
    e.preventDefault();
    clearHold();
    s.zone='cards';
    if(s.page==='home' && swipe.row!==s.row){s.row=swipe.row;s.col=0;}
    const length=s.page==='channels'?currentChannels().length:cardIds().length;
    s.col=keepIn(s.col+(delta<0?3:-3),length);
    render();
  }
  swipe=null;
},{passive:false});
