'use strict';

function youtubePage() {
    const input = field('视频','', '关键词或 YouTube 链接');
    input.input.maxLength = 2048;
    const target = el('div');
    const shelves = {QUEUE:'播放队列', LATER:'稍后观看', SAVED:'我的收藏', HISTORY:'观看历史', FOLLOWING:'本机订阅'};
    const send = (op, data={}) => api('youtube',{op,...data});

    const oauthRow = row('账号登录配置','正在检查电视配置状态…',()=>openOAuthSheet(),otvLoading());
    const oauthVal = oauthRow.querySelector('.val');
    const oauthSub = oauthRow.querySelector('.sub');
    let oauthState = {configured:false, signedIn:false};

    function renderOAuthRow() {
        if (oauthState.signedIn) {
            oauthVal.textContent = '已登录';
            oauthSub.textContent = '电视已登录 YouTube 账号。如需更换客户端，请先在电视退出登录。';
        } else if (oauthState.configured) {
            oauthVal.textContent = '已配置';
            oauthSub.textContent = '可直接去电视「账号与同步」扫码登录，点此可查看教程或更新凭据。';
        } else {
            oauthVal.textContent = '未配置';
            oauthSub.textContent = '免遥控器打字：用手机粘贴 Google TV OAuth 凭据并查看新手教程';
        }
    }

    async function refreshOAuth() {
        try {
            const res = await send('oauth_status');
            if (tab !== 'youtube') return;
            oauthState = {configured:!!res.configured, signedIn:!!res.signedIn};
            renderOAuthRow();
        } catch {
            if (tab !== 'youtube') return;
            oauthVal.textContent = '配置';
            oauthSub.textContent = '点击粘贴电视 OAuth 凭据并查看新手教程';
        }
    }

    function openOAuthSheet() {
        const guideCard = el('div','oauth-guide');
        guideCard.innerHTML =
            '<div class="oauth-guide-title">如何获取免费凭据（约 3 分钟）</div>'
            + '<ol class="oauth-steps">'
            + '<li>在 <a href="https://console.cloud.google.com/projectcreate" target="_blank" rel="noopener">Google Cloud</a> 创建项目，并启用 <a href="https://console.cloud.google.com/apis/library/youtube.googleapis.com" target="_blank" rel="noopener">YouTube Data API v3</a></li>'
            + '<li>在 <a href="https://console.cloud.google.com/auth/overview" target="_blank" rel="noopener">OAuth 同意屏幕</a> 选「外部」，并将自己的 Gmail 加入<strong>测试用户</strong></li>'
            + '<li>在 <a href="https://console.cloud.google.com/auth/clients" target="_blank" rel="noopener">OAuth 客户端</a> 创建 <strong>电视和输入受限设备</strong> 类型客户端，复制下方两项粘贴即可</li>'
            + '</ol>'
            + '<a class="oauth-tutorial-link" href="/youtube-oauth.html" target="_blank" rel="noopener">打开详细图文新手教程（含常见问题排查）↗</a>';

        const idField = field('Client ID','', 'xxx.apps.googleusercontent.com');
        idField.input.className = 'url';
        idField.input.maxLength = 512;
        idField.input.autocomplete = 'off';

        const secretField = field('Client Secret','', 'GOCSPX-...');
        secretField.input.type = 'password';
        secretField.input.className = 'url';
        secretField.input.maxLength = 512;
        secretField.input.autocomplete = 'off';

        const submitOAuth = () => {
            const clientId = idField.input.value.trim();
            const clientSecret = secretField.input.value.trim();
            idField.setError('');
            secretField.setError('');
            if (!/^[A-Za-z0-9_-]{3,256}\.apps\.googleusercontent\.com$/.test(clientId)) {
                return idField.setError('格式不正确：应以 .apps.googleusercontent.com 结尾');
            }
            if (!/^[A-Za-z0-9._-]{3,512}$/.test(clientSecret)) {
                return secretField.setError('请粘贴有效的 Client Secret');
            }
            task(async () => {
                await send('oauth_config', {clientId, clientSecret});
                secretField.input.value = '';
                oauthState.configured = true;
                renderOAuthRow();
                dismiss();
                return '已加密保存到电视，请回电视扫码登录';
            }, '正在加密保存到电视…', '保存失败：请确认电视未处于登录状态，且凭据格式无误。');
        };

        const body = [guideCard];
        if (oauthState.signedIn) {
            body.push(foot('当前电视已登录 YouTube 账号。如需更换 OAuth 客户端凭据，请先在电视端「账号与同步」中退出登录。'));
        } else {
            body.push(
                list(idField.label, secretField.label, row('加密保存到电视', null, submitOAuth, null, 'tint')),
                foot('凭据仅由电视 Android Keystore 加密保存在本机，不会回传或上传。请勿输入 Google 密码。')
            );
        }
        show('YouTube 电视登录配置', '关闭', null, ...body);
    }

    function inspect(item, source) {
        const video = item.id;
        function action(text, op, shelf) {
            return row(text,null,()=>task(async()=>{
                await send(op,{video,shelf});
                dismiss();
                if (source && op==='remove') await load(source);
                return op==='play'?'已发送到电视':op==='remove'?'已移除':'已添加';
            },'正在发送…','操作失败，请检查视频链接、电视连接或列表容量。'));
        }
        const actions = list(action('在电视播放','play'));
        for (const shelf of ['QUEUE','LATER','SAVED']) {
            if (source!==shelf) actions.append(action('加入'+shelves[shelf],'add',shelf));
        }
        if(item.owner && source!=='FOLLOWING') actions.append(action('订阅作者','add','FOLLOWING'));
        if (source) actions.append(action('从'+shelves[source]+'移除','remove',source));
        show(item.title || 'YouTube 视频','完成',null,actions);
    }
    async function load(source, query) {
        const data = source ? await send('list',{shelf:source}) : await send('search',{query});
        if (tab!=='youtube') return;
        const rows = list();
        for (const item of data.items) {
            const meta = [item.author,item.live?'直播':item.duration,item.dateLabel,
                item.seconds?'已看至 '+Math.floor(item.seconds/60)+' 分 '+item.seconds%60+' 秒':''].filter(Boolean);
            rows.append(row(item.title,meta.join(' · '),()=>inspect(item,source)));
        }
        target.replaceChildren(title(shelves[source] || '搜索结果'),data.items.length?rows:foot('暂无视频'));
    }
    function submit(){
        const query = input.input.value.trim();
        if(!query) return input.setError('请输入关键词或粘贴视频链接');
        if(query.includes('://')) return inspect({id:query});
        if(query.length>120) return input.setError('关键词最多 120 个字符');
        task(()=>load(null,query),'正在搜索…','暂时无法搜索，请检查电视网络或直接粘贴视频链接。');
    }
    input.input.onkeydown = e=>{ if(e.key==='Enter' && !e.isComposing) submit(); };
    const links = el('div','quick');
    for(const [key,text] of Object.entries(shelves)){
        const b=el('button','',text);
        b.onclick=()=>task(()=>load(key),'正在读取…');
        links.append(b);
    }
    const route = state.tubeRoute==='proxy' ? '自动选节点' : routeName(state.tubeRoute);
    const transport = list(row('网络连接',state.tubeProxy ? '跟随 Clash 代理总开关' : '代理已关闭，YouTube 使用直连',
        ()=>navigate('proxy'),state.tubeProxy ? 'Mihomo' : '直连'));
    if (state.tubeProxy) transport.append(row('视频线路','搜索、封面、播放及字幕使用同一线路策略',
        ()=>routes({youtube:true},state.tubeRoute),route));
    transport.append(oauthRow);
    content.append(transport,list(input.label,row('搜索或打开链接',null,submit,null,'tint')),
        foot('支持 youtube.com 与 youtu.be 的 HTTPS 视频链接。记录和收藏保存在这台电视上。'),
        links,target,list(row('电视返回直播',null,()=>task(async()=>{await send('tv');return '已返回直播';}))));
    refreshOAuth();
}
