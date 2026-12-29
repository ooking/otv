// All programme metadata, progress and playlists are illustrative and local.
const videos = [
  ['kyoto', '漫步京都，黄昏的街道', '散步日记', 1482, 582],
  ['car', '驾驶 911 穿越山海', '极速档案', 1038, 270],
  ['ramen', '一碗东京拉面的诞生', '食味研究所', 759, 531],
  ['deep', '潜入蓝色星球', '探索视界', 2140, 814],
  ['tokyo', '霓虹之夜 · 城市漫游', '散步日记', 1830, 383],
  ['rock', '一个人的山野露营', '野外生活', 1656, 1330],
  ['space', '从太空看地球', '航天手记', 0],
  ['fuji', '樱花季的富士山', '散步日记', 1050],
  ['guitar', '木吉他指弹现场', '原声放映室', 481],
  ['aurora', '在北极圈追逐极光', '探索视界', 1789],
  ['forest', '穿越森林的徒步路线', '野外生活', 1137],
  ['coast', '海边日落慢直播', '自然之声', 0],
  ['metro', '纽约街头的蓝调时刻', '散步日记', 900],
  ['cliff', '冰川湖畔的一天', '野外生活', 1839],
  ['snow', '雪山上的星空延时', '探索视界', 633],
  ['peaks', '航拍 · 山谷四季', '探索视界', 1290]
].map(([image,title,author,duration,position=0], id) =>
  ({id,image,title,author,duration,position}));

const channels = [
  ['CCTV-9 纪录', '地球脉动 · 群山', 'blue'],
  ['翡翠台', '城市速递', 'metro'],
  ['明珠台', '走进大自然', 'forest'],
  ['ViuTV', '深夜食堂', 'ramen'],
  ['凤凰卫视', '世界观察', 'space'],
  ['旅游卫视', '追光之旅', 'aurora']
].map(([name,title,image],id) => ({id,name,title,image}));

const shelves = {
  '继续观看':[0,1,2,3,4,5],
  '订阅更新':[7,13,3,12,10,9,0],
  '为你推荐':[9,5,7,4,8,10,15,14],
  '正在直播':[6,11],
  '城市漫步':[4,0,12,7],
  '自然纪录':[15,13,9,10,14,3]
};
const navigation = [
  ['search','搜索'], ['house','首页'], ['list-video','订阅'], ['radio','直播'],
  ['flame','热门'], ['history','观看历史'], ['bookmark','稍后观看'],
  ['heart','我的收藏'], ['library','播放队列'], ['tv','返回电视']
];
const scenes = {live:'电视直播', channels:'频道栏', quick:'快捷预览', home:'YouTube 首页', player:'播放器'};
const quickTabs = ['继续观看','订阅更新','为你推荐','搜索','进入首页'];
const historyIds = [...shelves['继续观看']];
const saved = [7,10], later = [5,8], queue = [];
const followed = new Set(['散步日记','野外生活','探索视界']);
const favorites = new Set([0,1,3]);
const allIds = videos.map(v => v.id);
function rowsFor(name, query) {
  switch (name) {
    case '首页': return Object.entries(shelves);
    case '订阅': return [...followed].map(author => [author, byAuthor(author)]);
    case '直播': return [['正在直播',shelves['正在直播']]];
    case '热门': return [['本周热门', [1,2,5,11,12,9,4,0]], ['自然纪录',shelves['自然纪录']]];
    case '观看历史': return [[name,historyIds]];
    case '稍后观看': return [[name,later]];
    case '我的收藏': return [[name,saved]];
    case '播放队列': return [[name,queue]];
    case '搜索': return [[query ? '搜索结果' : '热门搜索', allIds.filter(id => {
      const v = videos[id];
      return (v.title+v.author).toLowerCase().includes(query.trim().toLowerCase());
    })]];
    default: return [[name,byAuthor(name)]];
  }
}
function byAuthor(author) { return allIds.filter(id => videos[id].author === author); }
