import { describe, expect, it } from 'vitest';
import {
  baiduTeleplayToItem,
  doubanWeeklyToItem,
  iqiyiItemToDouban,
  isHotListId,
  mangoItemToDouban,
  tencentItemToDouban,
  youkuItemToDouban,
} from './douban-weekly';

describe('isHotListId', () => {
  it('白名单校验', () => {
    expect(isHotListId('douban_movie_weekly')).toBe(true);
    expect(isHotListId('baidu_teleplay')).toBe(true);
    expect(isHotListId('tencent_tv')).toBe(true);
    expect(isHotListId('tencent_anime')).toBe(true);
    expect(isHotListId('iqiyi_tv')).toBe(true);
    expect(isHotListId('iqiyi_anime')).toBe(true);
    expect(isHotListId('youku_tv')).toBe(true);
    expect(isHotListId('youku_anime')).toBe(true);
    expect(isHotListId('mango_tv')).toBe(true);
    expect(isHotListId('mango_variety')).toBe(true);
    expect(isHotListId('mango_anime')).toBe(true);
    expect(isHotListId('maoyan')).toBe(false);
    expect(isHotListId('')).toBe(false);
  });
});

describe('doubanWeeklyToItem', () => {
  it('评分、封面（原生地址优先）、isTv 正确映射', () => {
    const item = doubanWeeklyToItem(
      {
        id: 36808876,
        title: '奥德赛',
        rating: 8.6,
        cover_proxy: 'https://doubanio.viki.moe/view/photo/p1.jpg',
        cover: 'https://img9.doubanio.com/view/photo/p1.jpg',
      },
      false
    );
    expect(item).toEqual({
      id: '36808876',
      title: '奥德赛',
      cover: 'https://img9.doubanio.com/view/photo/p1.jpg',
      rating: '8.6',
      isTv: false,
    });
  });

  it('原生 cover 缺失时回退 cover_proxy，0 分不输出 rating', () => {
    const item = doubanWeeklyToItem(
      { id: 2, title: 'y', cover_proxy: 'https://doubanio.viki.moe/view/photo/p2.jpg' },
      true
    );
    expect(item).toMatchObject({ cover: 'https://doubanio.viki.moe/view/photo/p2.jpg', isTv: true });
    const zero = doubanWeeklyToItem({ id: 1, title: 'x', cover: 'c', rating: 0 }, true);
    expect(zero).toMatchObject({ cover: 'c', isTv: true });
    expect(zero?.rating).toBeUndefined();
  });

  it('缺 id、标题或封面的脏数据丢弃', () => {
    expect(doubanWeeklyToItem({ title: 'x', cover: 'c' }, false)).toBeUndefined();
    expect(doubanWeeklyToItem({ id: 1, cover: 'c' }, false)).toBeUndefined();
    expect(doubanWeeklyToItem({ id: 1, title: 'x' }, false)).toBeUndefined();
  });
});

describe('baiduTeleplayToItem', () => {
  it('用序号生成 id，不输出 rating', () => {
    expect(baiduTeleplayToItem({ title: '某剧', cover: 'https://img.example/1.jpg' }, 3)).toEqual({
      id: 'baidu_3',
      title: '某剧',
      cover: 'https://img.example/1.jpg',
      isTv: true,
    });
  });

  it('无海报条目丢弃', () => {
    expect(baiduTeleplayToItem({ title: '某剧', cover: null }, 0)).toBeUndefined();
  });
});

describe('四大平台榜单映射', () => {
  it('腾讯视频条目正确映射并优先竖图', () => {
    expect(
      tencentItemToDouban(
        {
          item_id: 'cid1',
          item_params: {
            cid: 'mzc123',
            title: '家在澳门',
            new_pic_vt: 'http://puui.qpic.cn/a/350',
            timelong: '更新至06集',
          },
        },
        0,
        true
      )
    ).toEqual({
      id: 'qq_mzc123',
      title: '家在澳门',
      cover: 'https://puui.qpic.cn/a/350',
      rating: '更新至06集',
      isTv: true,
    });
  });

  it('爱奇艺条目正确映射热度值', () => {
    expect(
      iqiyiItemToDouban(
        { id: '5585', title: '云初令', img: 'https://pic9.iqiyipic.com/a.jpg', mainIndex: '8288' },
        0,
        true
      )
    ).toEqual({
      id: 'iqiyi_5585',
      title: '云初令',
      cover: 'https://pic9.iqiyipic.com/a.jpg',
      rating: '热度8288',
      isTv: true,
    });
  });

  it('优酷条目自动将 http 封面升级为 https', () => {
    expect(
      youkuItemToDouban(
        { title: '隐瞒之事', img: 'http://m.ykimg.com/abc', summary: '限免04-05集' },
        2,
        true
      )
    ).toEqual({
      id: 'youku_2',
      title: '隐瞒之事',
      cover: 'https://m.ykimg.com/abc',
      rating: '限免04-05集',
      isTv: true,
    });
  });

  it('芒果TV条目正确映射更新状态', () => {
    expect(
      mangoItemToDouban(
        { clipId: '817372', title: '今天是太阳雨', img: '//2img.hitv.com/a.jpg', updateInfo: '全24集' },
        1,
        true
      )
    ).toEqual({
      id: 'mango_817372',
      title: '今天是太阳雨',
      cover: 'https://2img.hitv.com/a.jpg',
      rating: '全24集',
      isTv: true,
    });
  });
});
