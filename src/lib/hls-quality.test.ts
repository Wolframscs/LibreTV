import { describe, expect, it } from 'vitest';
import {
  buildQualityOptions,
  formatHlsQualityLabel,
  pickHighestQualityLevel,
} from './hls-quality';

describe('pickHighestQualityLevel', () => {
  it('returns -1 for empty levels', () => {
    expect(pickHighestQualityLevel([])).toBe(-1);
  });

  it('picks the highest resolution level', () => {
    expect(
      pickHighestQualityLevel([
        { height: 480, bitrate: 800_000 },
        { height: 1080, bitrate: 4_000_000 },
        { height: 720, bitrate: 2_000_000 },
      ])
    ).toBe(1);
  });

  it('uses bitrate as tiebreaker when heights are equal', () => {
    expect(
      pickHighestQualityLevel([
        { height: 1080, width: 1920, bitrate: 3_000_000 },
        { height: 1080, width: 1920, bitrate: 6_000_000 },
      ])
    ).toBe(1);
  });

  it('falls back to bitrate when heights are missing', () => {
    expect(
      pickHighestQualityLevel([
        { bitrate: 1_500_000 },
        { bitrate: 5_000_000 },
        { bitrate: 2_500_000 },
      ])
    ).toBe(1);
  });
});

describe('formatHlsQualityLabel', () => {
  it('formats standard heights with qualityLabel', () => {
    expect(formatHlsQualityLabel({ height: 2160 }, 0)).toBe('4K');
    expect(formatHlsQualityLabel({ height: 1080 }, 0)).toBe('1080P');
  });

  it('falls back to bitrate or index when height is missing', () => {
    expect(formatHlsQualityLabel({ bitrate: 3_500_000 }, 0)).toBe('3.5M');
    expect(formatHlsQualityLabel({}, 2)).toBe('线路 3');
  });
});

describe('buildQualityOptions', () => {
  it('sorts options from highest to lowest and appends Auto', () => {
    const options = buildQualityOptions(
      [
        { height: 720, bitrate: 2_000_000 },
        { height: 2160, bitrate: 12_000_000 },
        { height: 1080, bitrate: 4_500_000 },
      ],
      1
    );
    expect(options).toEqual([
      { label: '4K', levelIndex: 1, default: true },
      { label: '1080P', levelIndex: 2, default: false },
      { label: '720P', levelIndex: 0, default: false },
      { label: '自动', levelIndex: -1, default: false },
    ]);
  });

  it('disambiguates duplicate resolutions using bitrate', () => {
    const options = buildQualityOptions(
      [
        { height: 1080, bitrate: 3_000_000 },
        { height: 1080, bitrate: 6_000_000 },
      ],
      1
    );
    expect(options[0].label).toBe('1080P (6.0M)');
    expect(options[1].label).toBe('1080P (3.0M)');
    expect(options[2]).toEqual({ label: '自动', levelIndex: -1, default: false });
  });
});
