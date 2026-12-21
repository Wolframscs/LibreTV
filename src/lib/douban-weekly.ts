import type { DoubanItem } from './types';
import { fetchUpstream, getCache, setCache } from './fetch-utils';

/**
 * 影视热榜聚合：
 * 1. 豆瓣五个周榜 + 百度热播剧榜（经 60s API 免 key）
 * 2. 四大主流视频平台公开热播榜（腾讯视频、爱奇艺、优酷、芒果TV）
 * 统一在服务端转发 + 1 小时内存缓存 + 字段归一为 DoubanItem。
 */

const CACHE_TTL = 60 * 60 * 1000;
const UA = 'LibreTV (+https://github.com/LibreSpark/LibreTV)';
const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

const FALLBACK_BASE = 'https://60s.viki.moe';

function apiBase(): string {
  return (process.env['60S_API_BASE'] || 'https://60s.crystelf.top').replace(/\/+$/, '');
}

/** 榜单标识：豆瓣五个周榜 + 百度热播剧 + 腾讯/爱奇艺/优酷/芒果TV 热播榜 */
export const HOT_LIST_IDS = [
  'douban_movie_weekly',
  'douban_tv_chinese',
  'douban_tv_global',
  'douban_show_chinese',
  'douban_show_global',
  'baidu_teleplay',
  'tencent_tv',
  'tencent_movie',
  'tencent_anime',
  'iqiyi_tv',
  'iqiyi_movie',
  'iqiyi_anime',
  'youku_tv',
  'youku_anime',
  'mango_tv',
  'mango_variety',
  'mango_anime',
] as const;

export type HotListId = (typeof HOT_LIST_IDS)[number];

export function isHotListId(id: string): id is HotListId {
  return (HOT_LIST_IDS as readonly string[]).includes(id);
}

const DOUBAN_WEEKLY_CATEGORY: Partial<Record<HotListId, string>> = {
  douban_movie_weekly: 'movie',
  douban_tv_chinese: 'tv_chinese',
  douban_tv_global: 'tv_global',
  douban_show_chinese: 'show_chinese',
  douban_show_global: 'show_global',
};

function normalizeImageUrl(url?: string | null): string {
  if (!url) return '';
  const trimmed = url.trim();
  if (trimmed.startsWith('//')) return `https:${trimmed}`;
  if (trimmed.startsWith('http://')) return `https://${trimmed.slice('http://'.length)}`;
  return trimmed;
}

// —— 60s API 原始结构（只取用到的字段） ——

interface DoubanWeeklyRaw {
  id?: number | string;
  title?: string;
  rating?: number;
  cover_proxy?: string;
  cover?: string;
}

interface BaiduTeleplayRaw {
  title?: string;
  cover?: string | null;
}

interface SixtyResponse<T> {
  code?: number;
  data?: T;
}

// —— 四大平台原始结构（只取用到的字段） ——

interface TencentCardParams {
  cid?: string;
  title?: string;
  new_pic_vt?: string;
  new_pic_hz?: string;
  timelong?: string;
  opinion_score?: string;
}

interface TencentCardRaw {
  item_id?: string;
  item_params?: TencentCardParams;
}

interface TencentPageDataResponse {
  data?: {
    has_next_page?: boolean;
    next_page_context?: Record<string, unknown>;
    module_list_datas?: Array<{
      module_datas?: Array<{
        item_data_lists?: {
          item_datas?: TencentCardRaw[];
        };
      }>;
    }>;
  };
}

interface IqiyiRankRaw {
  id?: string | number;
  aid?: string | number;
  title?: string;
  img?: string;
  mainIndex?: string | number;
}

interface IqiyiRankResponse {
  data?: {
    items?: Array<{
      contents?: IqiyiRankRaw[];
    }>;
  };
}

interface IqiyiRecommendRaw {
  albumId?: string | number;
  name?: string;
  imageUrl?: string;
  score?: number;
  latestOrder?: number;
  videoCount?: number;
}

interface IqiyiRecommendResponse {
  data?: {
    list?: IqiyiRecommendRaw[];
  };
}

interface YoukuItemRaw {
  title?: string;
  img?: string;
  summary?: string;
  videoLink?: string;
}

interface YoukuCategoryResponse {
  data?: {
    filterData?: {
      session?: Record<string, unknown>;
      listData?: YoukuItemRaw[];
    };
  };
}

interface MangoItemRaw {
  clipId?: string | number;
  title?: string;
  img?: string;
  updateInfo?: string;
}

interface MangoListResponse {
  data?: {
    hitDocs?: MangoItemRaw[];
  };
}

/** 豆瓣周榜条目 → DoubanItem；缺标题或封面的脏数据丢弃 */
export function doubanWeeklyToItem(raw: DoubanWeeklyRaw, isTv: boolean): DoubanItem | undefined {
  const cover = raw.cover || raw.cover_proxy;
  if (!raw.id || !raw.title || !cover) return undefined;
  return {
    id: String(raw.id),
    title: raw.title,
    cover,
    rating: raw.rating && raw.rating > 0 ? String(raw.rating) : undefined,
    isTv,
  };
}

/** 百度热播剧条目 → DoubanItem；无评分，海报为空的条目丢弃 */
export function baiduTeleplayToItem(raw: BaiduTeleplayRaw, index: number): DoubanItem | undefined {
  if (!raw.title || !raw.cover) return undefined;
  return {
    id: `baidu_${index}`,
    title: raw.title,
    cover: raw.cover,
    isTv: true,
  };
}

/** 腾讯视频热播条目 → DoubanItem */
export function tencentItemToDouban(raw: TencentCardRaw, index: number, isTv: boolean): DoubanItem | undefined {
  const p = raw.item_params;
  const title = p?.title?.trim();
  const cover = normalizeImageUrl(p?.new_pic_vt || p?.new_pic_hz);
  if (!title || !cover) return undefined;
  const badge = (p?.opinion_score && Number(p.opinion_score) > 0 ? p.opinion_score : p?.timelong)?.trim();
  return {
    id: `qq_${p?.cid || raw.item_id || index}`,
    title,
    cover,
    rating: badge || undefined,
    isTv,
  };
}

/** 爱奇艺实时热度榜条目 → DoubanItem */
export function iqiyiItemToDouban(raw: IqiyiRankRaw, index: number, isTv: boolean): DoubanItem | undefined {
  const title = raw.title?.trim();
  const cover = normalizeImageUrl(raw.img);
  if (!title || !cover) return undefined;
  const heat = raw.mainIndex ? `热度${raw.mainIndex}` : undefined;
  return {
    id: `iqiyi_${raw.id || raw.aid || index}`,
    title,
    cover,
    rating: heat,
    isTv,
  };
}

/** 优酷热度榜条目 → DoubanItem */
export function youkuItemToDouban(raw: YoukuItemRaw, index: number, isTv: boolean): DoubanItem | undefined {
  const title = raw.title?.trim();
  const cover = normalizeImageUrl(raw.img);
  if (!title || !cover) return undefined;
  const badge = raw.summary?.trim() || undefined;
  return {
    id: `youku_${index}`,
    title,
    cover,
    rating: badge,
    isTv,
  };
}

/** 芒果TV热播条目 → DoubanItem */
export function mangoItemToDouban(raw: MangoItemRaw, index: number, isTv: boolean): DoubanItem | undefined {
  const title = raw.title?.trim();
  const cover = normalizeImageUrl(raw.img);
  if (!title || !cover) return undefined;
  const badge = raw.updateInfo?.trim() || undefined;
  return {
    id: `mango_${raw.clipId || index}`,
    title,
    cover,
    rating: badge,
    isTv,
  };
}

function assertArray<T>(value: unknown, what: string): T[] {
  if (!Array.isArray(value)) throw new Error(`${what}数据异常`);
  return value as T[];
}

async function fetchSixtyJson(path: string): Promise<unknown> {
  const primary = apiBase();
  const bases = primary === FALLBACK_BASE ? [primary] : [primary, FALLBACK_BASE];

  let lastError: unknown;
  for (const base of bases) {
    try {
      const res = await fetchUpstream(`${base}${path}`, {
        timeoutMs: 8000,
        headers: { 'User-Agent': UA, Accept: 'application/json' },
      });
      if (!res.ok) throw new Error(`60s API 响应异常 (${res.status})`);
      return await res.json();
    } catch (err) {
      lastError = err;
    }
  }
  throw lastError instanceof Error ? lastError : new Error('60s API 请求失败');
}

async function fetchTencentHot(channelId: string, isTv: boolean): Promise<DoubanItem[]> {
  const items: DoubanItem[] = [];
  const seen = new Set<string>();
  let pageContext: Record<string, unknown> = { page_index: '1' };

  // 连续拉取最多 4 页（约 60 部热播作品）；后续页失败时保留已获取的首页数据
  for (let page = 0; page < 4; page++) {
    try {
      const res = await fetchUpstream(
        'https://pbaccess.video.qq.com/trpc.universal_backend_service.page_server_rpc.PageServer/GetPageData?video_appid=1000005&vplatform=2',
        {
          method: 'POST',
          timeoutMs: 8000,
          headers: {
            'User-Agent': BROWSER_UA,
            'Content-Type': 'application/json',
            Accept: 'application/json',
            Referer: 'https://v.qq.com/',
          },
          body: JSON.stringify({
            page_params: {
              channel_id: channelId,
              filter_params: 'itype=-1&iarea=-1&iyear=-1&sort=75',
              page_type: 'channel_operation',
              page_id: 'channel_list_second_page',
            },
            page_context: pageContext,
            page_bypass_params: {
              params: {
                caller_id: '3000010',
                data_mode: 'default',
                page_id: 'channel_list_second_page',
                page_type: 'channel_operation',
                platform_id: '2',
                user_mode: 'default',
              },
              scene: 'operation',
              app_version: '',
            },
          }),
        }
      );
      if (!res.ok) {
        if (page === 0) throw new Error(`腾讯视频热榜响应异常 (${res.status})`);
        break;
      }
      const raw = (await res.json()) as TencentPageDataResponse;
      for (const mod of raw.data?.module_list_datas ?? []) {
        for (const md of mod.module_datas ?? []) {
          for (const card of md.item_data_lists?.item_datas ?? []) {
            const mapped = tencentItemToDouban(card, items.length, isTv);
            if (mapped && !seen.has(mapped.title)) {
              seen.add(mapped.title);
              items.push(mapped);
            }
          }
        }
      }
      if (items.length >= 60 || !raw.data?.has_next_page || !raw.data?.next_page_context) break;
      pageContext = raw.data.next_page_context;
    } catch (err) {
      if (page === 0) throw err;
      break;
    }
  }
  return items.slice(0, 60);
}

async function fetchIqiyiHot(categoryId: number, isTv: boolean): Promise<DoubanItem[]> {
  // 实时热度榜 Top 25 + 热门片库 48 部并行拉取并去重合并（约 50~60 部）
  const [rankRes, recRes] = await Promise.allSettled([
    fetchUpstream(`https://mesh.if.iqiyi.com/portal/pcw/rankList/comSecRankList?category_id=${categoryId}`, {
      timeoutMs: 8000,
      headers: {
        'User-Agent': BROWSER_UA,
        Accept: 'application/json',
        Referer: 'https://www.iqiyi.com/',
      },
    }),
    fetchUpstream(
      `https://pcw-api.iqiyi.com/search/recommend/list?channel_id=${categoryId}&page_id=1&ret_num=48&mode=11`,
      {
        timeoutMs: 8000,
        headers: {
          'User-Agent': BROWSER_UA,
          Accept: 'application/json',
          Referer: 'https://www.iqiyi.com/',
        },
      }
    ),
  ]);

  const items: DoubanItem[] = [];
  const seen = new Set<string>();

  if (rankRes.status === 'fulfilled' && rankRes.value.ok) {
    const raw = (await rankRes.value.json()) as IqiyiRankResponse;
    const list = raw.data?.items?.[0]?.contents ?? [];
    for (const entry of list) {
      const mapped = iqiyiItemToDouban(entry, items.length, isTv);
      if (mapped && !seen.has(mapped.title)) {
        seen.add(mapped.title);
        items.push(mapped);
      }
    }
  }

  if (recRes.status === 'fulfilled' && recRes.value.ok) {
    const raw = (await recRes.value.json()) as IqiyiRecommendResponse;
    const list = raw.data?.list ?? [];
    for (const entry of list) {
      const title = entry.name?.trim();
      const cover = normalizeImageUrl(entry.imageUrl);
      if (!title || !cover || seen.has(title)) continue;
      let badge: string | undefined;
      if (entry.score && entry.score > 0) badge = String(entry.score);
      else if (entry.latestOrder && entry.videoCount && entry.latestOrder >= entry.videoCount) badge = `全${entry.videoCount}集`;
      else if (entry.latestOrder) badge = `更新至${entry.latestOrder}集`;
      seen.add(title);
      items.push({
        id: `iqiyi_${entry.albumId || items.length}`,
        title,
        cover,
        rating: badge,
        isTv,
      });
    }
  }

  if (items.length === 0) throw new Error('爱奇艺热榜响应异常');
  return items.slice(0, 60);
}

async function fetchYoukuHot(typeName: string, isTv: boolean): Promise<DoubanItem[]> {
  const params = encodeURIComponent(JSON.stringify({ type: typeName, sort: '7' }));
  const headers = {
    'User-Agent': BROWSER_UA,
    Accept: 'application/json',
    Referer: 'https://www.youku.com/category/show/c_97.html',
  };
  const res1 = await fetchUpstream(
    `https://www.youku.com/category/data?params=${params}&optionRefresh=1&pageNo=1`,
    { timeoutMs: 8000, headers }
  );
  if (!res1.ok) throw new Error(`优酷热榜响应异常 (${res1.status})`);
  const raw1 = (await res1.json()) as YoukuCategoryResponse;

  const items: DoubanItem[] = [];
  const seen = new Set<string>();
  const appendList = (list?: YoukuItemRaw[]) => {
    for (const entry of list ?? []) {
      const mapped = youkuItemToDouban(entry, items.length, isTv);
      if (mapped && !seen.has(mapped.title)) {
        seen.add(mapped.title);
        items.push(mapped);
      }
    }
  };
  appendList(raw1.data?.filterData?.listData);

  // 利用第 1 页返回的 session 续拉第 2 页（合计约 56 部）
  const session = raw1.data?.filterData?.session;
  if (session) {
    try {
      const encSess = encodeURIComponent(JSON.stringify(session));
      const res2 = await fetchUpstream(
        `https://www.youku.com/category/data?session=${encSess}&params=${params}&pageNo=2`,
        { timeoutMs: 8000, headers }
      );
      if (res2.ok) {
        const raw2 = (await res2.json()) as YoukuCategoryResponse;
        appendList(raw2.data?.filterData?.listData);
      }
    } catch {
      // 续页失败忽略，保留首页结果
    }
  }
  return items.slice(0, 60);
}

async function fetchMangoHot(channelId: number, isTv: boolean): Promise<DoubanItem[]> {
  // 并行拉取第 1、2 页（每页 30 部，合计 60 部）
  const makeUrl = (pn: number) =>
    `https://pianku.api.mgtv.com/rider/list/pcweb/v3?allowedRC=1&platform=pcweb&channelId=${channelId}&pn=${pn}&pc=30&hudong=1&_support=10000000&kind=a1&area=a1&year=all&chargeInfo=a1&sort=c2`;
  const headers = {
    'User-Agent': BROWSER_UA,
    Accept: 'application/json',
    Referer: 'https://www.mgtv.com/',
  };
  const [r1, r2] = await Promise.allSettled([
    fetchUpstream(makeUrl(1), { timeoutMs: 8000, headers }),
    fetchUpstream(makeUrl(2), { timeoutMs: 8000, headers }),
  ]);

  const items: DoubanItem[] = [];
  const seen = new Set<string>();
  for (const r of [r1, r2]) {
    if (r.status !== 'fulfilled' || !r.value.ok) continue;
    const raw = (await r.value.json()) as MangoListResponse;
    for (const entry of raw.data?.hitDocs ?? []) {
      const mapped = mangoItemToDouban(entry, items.length, isTv);
      if (mapped && !seen.has(mapped.title)) {
        seen.add(mapped.title);
        items.push(mapped);
      }
    }
  }
  if (items.length === 0) throw new Error('芒果TV热榜响应异常');
  return items.slice(0, 60);
}

export async function fetchHotList(id: HotListId): Promise<DoubanItem[]> {
  const cacheKey = `hot-list:${id}`;
  const cached = getCache<DoubanItem[]>(cacheKey);
  if (cached) return cached;

  let items: DoubanItem[];

  const category = DOUBAN_WEEKLY_CATEGORY[id];
  if (category) {
    const raw = (await fetchSixtyJson(`/v2/douban/weekly/${category}`)) as SixtyResponse<DoubanWeeklyRaw[]>;
    const isTv = id !== 'douban_movie_weekly';
    items = assertArray<DoubanWeeklyRaw>(raw.data, '豆瓣周榜')
      .map((entry) => doubanWeeklyToItem(entry, isTv))
      .filter((item): item is DoubanItem => item !== undefined);
  } else {
    switch (id) {
      case 'baidu_teleplay': {
        const raw = (await fetchSixtyJson('/v2/baidu/teleplay')) as SixtyResponse<BaiduTeleplayRaw[]>;
        items = assertArray<BaiduTeleplayRaw>(raw.data, '百度热播剧榜')
          .map((entry, i) => baiduTeleplayToItem(entry, i))
          .filter((item): item is DoubanItem => item !== undefined);
        break;
      }
      case 'tencent_tv':
        items = await fetchTencentHot('100113', true);
        break;
      case 'tencent_movie':
        items = await fetchTencentHot('100173', false);
        break;
      case 'tencent_anime':
        items = await fetchTencentHot('100119', true);
        break;
      case 'iqiyi_tv':
        items = await fetchIqiyiHot(2, true);
        break;
      case 'iqiyi_movie':
        items = await fetchIqiyiHot(1, false);
        break;
      case 'iqiyi_anime':
        items = await fetchIqiyiHot(4, true);
        break;
      case 'youku_tv':
        items = await fetchYoukuHot('电视剧', true);
        break;
      case 'youku_anime':
        items = await fetchYoukuHot('动漫', true);
        break;
      case 'mango_tv':
        items = await fetchMangoHot(2, true);
        break;
      case 'mango_variety':
        items = await fetchMangoHot(1, true);
        break;
      case 'mango_anime':
        items = await fetchMangoHot(50, true);
        break;
      default:
        throw new Error(`未知榜单: ${id}`);
    }
  }

  if (items.length === 0) throw new Error('榜单数据为空');

  setCache(cacheKey, items, CACHE_TTL);
  return items;
}
