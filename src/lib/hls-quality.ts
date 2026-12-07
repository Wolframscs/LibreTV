import { qualityLabel } from './quality';

/** 与 hls.js Level 对齐的最小字段子集，便于单测 */
export interface HlsQualityLevel {
  height?: number;
  width?: number;
  bitrate?: number;
}

export interface QualityOption {
  /** 展示文本（如 4K、1080P、720P、自动） */
  label: string;
  /** 对应 hls.levels 的下标；-1 表示自动 ABR */
  levelIndex: number;
  /** 是否当前选中 */
  default: boolean;
}

/**
 * 选出最高清晰度档位下标：优先按 height 降序，其次 width，再次 bitrate。
 * 列表为空返回 -1。
 */
export function pickHighestQualityLevel(levels: ReadonlyArray<HlsQualityLevel>): number {
  if (levels.length === 0) return -1;
  let bestIndex = 0;
  for (let i = 1; i < levels.length; i++) {
    const a = levels[i];
    const b = levels[bestIndex];
    const hA = a.height ?? 0;
    const hB = b.height ?? 0;
    if (hA !== hB) {
      if (hA > hB) bestIndex = i;
      continue;
    }
    const wA = a.width ?? 0;
    const wB = b.width ?? 0;
    if (wA !== wB) {
      if (wA > wB) bestIndex = i;
      continue;
    }
    const brA = a.bitrate ?? 0;
    const brB = b.bitrate ?? 0;
    if (brA > brB) bestIndex = i;
  }
  return bestIndex;
}

function formatBitrate(bitrate?: number): string {
  if (!bitrate || bitrate <= 0) return '';
  if (bitrate >= 1_000_000) return `${(bitrate / 1_000_000).toFixed(1)}M`;
  return `${Math.round(bitrate / 1000)}K`;
}

/** 单个档位的基础展示标签 */
export function formatHlsQualityLabel(level: HlsQualityLevel, index: number): string {
  const fromHeight = qualityLabel(level.height);
  if (fromHeight) return fromHeight;
  const br = formatBitrate(level.bitrate);
  if (br) return br;
  return `线路 ${index + 1}`;
}

/**
 * 构造播放器清晰度下拉选项：
 * - 按画质从高到低排序（height → width → bitrate）；
 * - 若有同名档位（如两个 1080P 不同码率），自动附加码率后缀区分；
 * - 末尾追加「自动」档位（levelIndex = -1）。
 */
export function buildQualityOptions(
  levels: ReadonlyArray<HlsQualityLevel>,
  activeLevelIndex: number
): QualityOption[] {
  if (levels.length === 0) return [];

  const indexed = levels.map((level, index) => ({
    level,
    index,
    baseLabel: formatHlsQualityLabel(level, index),
  }));

  // 统计基础标签出现次数，用于对同分辨率多码率补后缀
  const labelCounts = new Map<string, number>();
  for (const item of indexed) {
    labelCounts.set(item.baseLabel, (labelCounts.get(item.baseLabel) ?? 0) + 1);
  }

  // 从高到低排序
  indexed.sort((a, b) => {
    const hDiff = (b.level.height ?? 0) - (a.level.height ?? 0);
    if (hDiff !== 0) return hDiff;
    const wDiff = (b.level.width ?? 0) - (a.level.width ?? 0);
    if (wDiff !== 0) return wDiff;
    return (b.level.bitrate ?? 0) - (a.level.bitrate ?? 0);
  });

  const options: QualityOption[] = indexed.map((item) => {
    const dup = (labelCounts.get(item.baseLabel) ?? 0) > 1;
    const br = dup ? formatBitrate(item.level.bitrate) : '';
    const label = br ? `${item.baseLabel} (${br})` : item.baseLabel;
    return {
      label,
      levelIndex: item.index,
      default: activeLevelIndex === item.index,
    };
  });

  options.push({
    label: '自动',
    levelIndex: -1,
    default: activeLevelIndex === -1,
  });

  return options;
}
