#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <vector>

namespace {

inline int clamp_int(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline float clamp_float(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline void sample_rgb(
    const uint8_t* base,
    jlong cap,
    int rowStride,
    int pxStride,
    int x,
    int y,
    int& r,
    int& g,
    int& b
) {
    jlong off = static_cast<jlong>(y) * rowStride + static_cast<jlong>(x) * pxStride;
    if (off < 0 || off + 2 >= cap) {
        r = 0;
        g = 0;
        b = 0;
        return;
    }
    r = base[off];
    g = base[off + 1];
    b = base[off + 2];
}

inline void sample_luma_sat(
    const uint8_t* base,
    jlong cap,
    int rowStride,
    int pxStride,
    int x,
    int y,
    int& luma,
    int& sat
) {
    int r = 0, g = 0, b = 0;
    sample_rgb(base, cap, rowStride, pxStride, x, y, r, g, b);
    int maxC = std::max(r, std::max(g, b));
    int minC = std::min(r, std::min(g, b));
    luma = (r + g + b) / 3;
    sat = maxC - minC;
}

inline bool match_rgb(int r, int g, int b, int tr, int tg, int tb, int tol) {
    return std::abs(r - tr) <= tol &&
           std::abs(g - tg) <= tol &&
           std::abs(b - tb) <= tol;
}

inline bool is_fish_color(
    int r,
    int g,
    int b,
    int fishR,
    int fishG,
    int fishB,
    int tol,
    bool useDefaultVariants
) {
    if (match_rgb(r, g, b, fishR, fishG, fishB, tol)) return true;
    if (useDefaultVariants) {
        // Known Roblox Fisch fish marker RGB shades across lighting/time-of-day:
        // #434B5B (67,75,91) primary, #4A4A5C (74,74,92), #47515D (71,81,93)
        if (match_rgb(r, g, b, 74, 74, 92, tol)) return true;
        if (match_rgb(r, g, b, 71, 81, 93, tol)) return true;
    }
    return false;
}

inline bool is_white_bar_color(int r, int g, int b, int tol) {
    int minThr = 255 - tol;
    if (r < minThr || g < minThr || b < minThr) return false;
    int maxC = std::max(r, std::max(g, b));
    int minC = std::min(r, std::min(g, b));
    return (maxC - minC) <= (tol + 16);
}

inline bool is_arrow_color(int r, int g, int b, int tol) {
    // Official Roblox Fisch moving-bar / directional arrow colors:
    // #848587 (132,133,135 - BGR 0x878584), #878584 (135,133,132), #787773 (120,119,115), #7A7873 (122,120,115)
    if (match_rgb(r, g, b, 132, 133, 135, tol)) return true;
    if (match_rgb(r, g, b, 135, 133, 132, tol)) return true;
    if (match_rgb(r, g, b, 120, 119, 115, tol)) return true;
    if (match_rgb(r, g, b, 122, 120, 115, tol)) return true;
    return false;
}

int score_reel_row(
    const uint8_t* base,
    jlong cap,
    int rowStride,
    int pxStride,
    int x0,
    int trackLen,
    int row,
    int height,
    int fishR,
    int fishG,
    int fishB,
    int fishTol,
    bool useDefaultVariants,
    int whiteTol,
    int arrowTol
) {
    if (row < 4 || row >= height - 4) return 0;

    int whiteRun = 0;
    int maxWhiteRun = 0;
    int bestWhiteCenter = -1;
    int darkNeutralPx = 0;
    int totalWhitePx = 0;
    int fishVertHits = 0;
    int arrowHits = 0;
    int gapCount = 0;
    const int maxGap = std::max(8, trackLen / 22);

    for (int i = 0; i < trackLen; i += 2) {
        int r = 0, g = 0, b = 0;
        sample_rgb(base, cap, rowStride, pxStride, x0 + i, row, r, g, b);
        int maxC = std::max(r, std::max(g, b));
        int minC = std::min(r, std::min(g, b));
        int luma = (r + g + b) / 3;
        int sat = maxC - minC;

        if (is_fish_color(r, g, b, fishR, fishG, fishB, fishTol, useDefaultVariants)) {
            int ru = 0, gu = 0, bu = 0, rd = 0, gd = 0, bd = 0;
            sample_rgb(base, cap, rowStride, pxStride, x0 + i, row - 2, ru, gu, bu);
            sample_rgb(base, cap, rowStride, pxStride, x0 + i, row + 2, rd, gd, bd);
            if (is_fish_color(ru, gu, bu, fishR, fishG, fishB, fishTol, useDefaultVariants) ||
                is_fish_color(rd, gd, bd, fishR, fishG, fishB, fishTol, useDefaultVariants)) {
                fishVertHits += 2;
            }
        }

        if (is_white_bar_color(r, g, b, whiteTol)) {
            whiteRun += 2 + gapCount;
            gapCount = 0;
            totalWhitePx += 2;
            if (whiteRun > maxWhiteRun) {
                maxWhiteRun = whiteRun;
                bestWhiteCenter = i - whiteRun / 2;
            }
        } else {
            if (whiteRun > 0) {
                gapCount += 2;
                if (gapCount > maxGap) {
                    whiteRun = 0;
                    gapCount = 0;
                }
            }
            if (is_arrow_color(r, g, b, arrowTol)) {
                arrowHits += 2;
            }
            if (luma >= 12 && luma < 120 && sat < 55) {
                darkNeutralPx += 2;
            }
        }
    }

    int minBar = std::max(10, static_cast<int>(trackLen * 0.055f));
    int maxBar = static_cast<int>(trackLen * 0.82f);

    // Case A: White catch bar clearly visible
    if (maxWhiteRun >= minBar && maxWhiteRun <= maxBar &&
        totalWhitePx <= static_cast<int>(trackLen * 0.86f) &&
        (darkNeutralPx >= static_cast<int>(trackLen * 0.06f) || fishVertHits >= 2) &&
        bestWhiteCenter >= 0) {
        int cx = x0 + clamp_int(bestWhiteCenter, 0, trackLen - 1);
        int ru = 0, gu = 0, bu = 0, rd = 0, gd = 0, bd = 0;
        sample_rgb(base, cap, rowStride, pxStride, cx, row - 4, ru, gu, bu);
        sample_rgb(base, cap, rowStride, pxStride, cx, row + 4, rd, gd, bd);
        if (is_white_bar_color(ru, gu, bu, whiteTol + 14) &&
            is_white_bar_color(rd, gd, bd, whiteTol + 14)) {
            return maxWhiteRun + darkNeutralPx + fishVertHits * 24 + arrowHits * 4;
        }
    }

    // Case B: Dimmed/moving bar mode (exact fish RGB color + grey arrow color #848587/#787773)
    if (fishVertHits >= 2 && arrowHits >= 6 && darkNeutralPx >= static_cast<int>(trackLen * 0.14f)) {
        return darkNeutralPx + fishVertHits * 28 + arrowHits * 10;
    }

    return 0;
}

} // namespace

extern "C" {

JNIEXPORT jfloatArray JNICALL
Java_com_dorian_drift_vision_DriftVision_nativeDetectShake(
    JNIEnv* env,
    jobject,
    jobject byteBuffer,
    jint width,
    jint height,
    jint rowStride,
    jint pxStride,
    jfloat roiL,
    jfloat roiT,
    jfloat roiR,
    jfloat roiB,
    jfloat exL,
    jfloat exT,
    jfloat exR,
    jfloat exB
) {
    jfloat out[3] = { 0.0f, 0.5f, 0.5f };
    jfloatArray res = env->NewFloatArray(3);

    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(byteBuffer));
    jlong cap = env->GetDirectBufferCapacity(byteBuffer);
    if (!base || cap <= 0 || width < 64 || height < 64) {
        env->SetFloatArrayRegion(res, 0, 3, out);
        return res;
    }

    int x0 = clamp_int(static_cast<int>(roiL * width), 8, width - 9);
    int x1 = clamp_int(static_cast<int>(roiR * width), x0 + 16, width - 8);
    int y0 = clamp_int(static_cast<int>(roiT * height), 8, height - 9);
    int y1 = clamp_int(static_cast<int>(roiB * height), y0 + 16, height - 8);

    bool hasExclude = (exR > exL && exB > exT);
    int exX0 = hasExclude ? static_cast<int>(exL * width) - 16 : -1;
    int exY0 = hasExclude ? static_cast<int>(exT * height) - 16 : -1;
    int exX1 = hasExclude ? static_cast<int>(exR * width) + 16 : -1;
    int exY1 = hasExclude ? static_cast<int>(exB * height) + 16 : -1;

    int stepX = clamp_int(width / 220, 4, 12);
    int stepY = clamp_int(height / 120, 4, 10);
    int maxHalfW = clamp_int(static_cast<int>(width * 0.095f), 40, 220);
    int maxHalfH = clamp_int(static_cast<int>(height * 0.085f), 26, 140);
    int minW = clamp_int(static_cast<int>(width * 0.028f), 28, 120);
    int minH = clamp_int(static_cast<int>(height * 0.030f), 20, 80);
    int glyphBridge = clamp_int(width / 110, 10, 26);

    float bestScore = 0.0f;
    float bestX = 0.5f;
    float bestY = 0.5f;

    for (int y = y0 + 16; y < y1 - 16; y += stepY) {
        for (int x = x0 + 20; x < x1 - 20; x += stepX) {
            if (hasExclude && x >= exX0 && x <= exX1 && y >= exY0 && y <= exY1) continue;

            int luma = 0, sat = 0;
            sample_luma_sat(base, cap, rowStride, pxStride, x, y, luma, sat);
            if (luma < 228 || sat > 24) continue;

            int left = x;
            int gap = 0;
            for (int sx = x - 2; sx >= std::max(x0, x - maxHalfW); sx -= 2) {
                int sl = 0, ss = 0;
                sample_luma_sat(base, cap, rowStride, pxStride, sx, y, sl, ss);
                if (sl > 224 && ss < 28) {
                    left = sx;
                    gap = 0;
                } else {
                    gap += 2;
                    if (gap > glyphBridge) break;
                }
            }

            int right = x;
            gap = 0;
            for (int sx = x + 2; sx <= std::min(x1, x + maxHalfW); sx += 2) {
                int sl = 0, ss = 0;
                sample_luma_sat(base, cap, rowStride, pxStride, sx, y, sl, ss);
                if (sl > 224 && ss < 28) {
                    right = sx;
                    gap = 0;
                } else {
                    gap += 2;
                    if (gap > glyphBridge) break;
                }
            }

            int spanW = right - left + 1;
            if (spanW < minW || spanW > maxHalfW * 2 - 4) continue;

            int cx = (left + right) / 2;

            int top = y;
            gap = 0;
            for (int sy = y - 2; sy >= std::max(y0, y - maxHalfH); sy -= 2) {
                int sl = 0, ss = 0;
                sample_luma_sat(base, cap, rowStride, pxStride, cx, sy, sl, ss);
                if (sl > 224 && ss < 28) {
                    top = sy;
                    gap = 0;
                } else {
                    gap += 2;
                    if (gap > glyphBridge) break;
                }
            }

            int bottom = y;
            gap = 0;
            for (int sy = y + 2; sy <= std::min(y1, y + maxHalfH); sy += 2) {
                int sl = 0, ss = 0;
                sample_luma_sat(base, cap, rowStride, pxStride, cx, sy, sl, ss);
                if (sl > 224 && ss < 28) {
                    bottom = sy;
                    gap = 0;
                } else {
                    gap += 2;
                    if (gap > glyphBridge) break;
                }
            }

            int spanH = bottom - top + 1;
            if (spanH < minH || spanH > maxHalfH * 2 - 4) continue;

            float aspect = static_cast<float>(spanW) / static_cast<float>(spanH);
            if (aspect < 0.65f || aspect > 3.6f) continue;

            int cy = (top + bottom) / 2;
            if (hasExclude && cx >= exX0 && cx <= exX1 && cy >= exY0 && cy <= exY1) continue;

            int outerNonWhite = 0;
            int outPts[4][2] = {
                { cx, clamp_int(top - 10, 0, height - 1) },
                { cx, clamp_int(bottom + 10, 0, height - 1) },
                { clamp_int(left - 10, 0, width - 1), cy },
                { clamp_int(right + 10, 0, width - 1), cy }
            };
            for (int p = 0; p < 4; ++p) {
                int ol = 0, os = 0;
                sample_luma_sat(base, cap, rowStride, pxStride, outPts[p][0], outPts[p][1], ol, os);
                if (ol < 220 || os > 35) outerNonWhite++;
            }
            if (outerNonWhite < 3) continue;

            int totalSamples = 0;
            int whiteSamples = 0;
            int darkGlyphSamples = 0;
            int innerStepX = std::max(2, spanW / 14);
            int innerStepY = std::max(2, spanH / 10);

            for (int sy = top + 2; sy <= bottom - 2; sy += innerStepY) {
                for (int sx = left + 2; sx <= right - 2; sx += innerStepX) {
                    int il = 0, is = 0;
                    sample_luma_sat(base, cap, rowStride, pxStride, sx, sy, il, is);
                    totalSamples++;
                    if (il > 224 && is < 30) {
                        whiteSamples++;
                    } else if (il < 120 && is < 45) {
                        darkGlyphSamples++;
                    }
                }
            }

            if (totalSamples < 12) continue;
            float whiteRatio = static_cast<float>(whiteSamples) / static_cast<float>(totalSamples);
            float darkRatio = static_cast<float>(darkGlyphSamples) / static_cast<float>(totalSamples);

            if (whiteRatio >= 0.34f && darkRatio >= 0.035f && darkRatio <= 0.45f) {
                float score = whiteRatio * 100.0f + darkRatio * 220.0f + outerNonWhite * 15.0f;
                if (score > bestScore) {
                    bestScore = score;
                    bestX = static_cast<float>(cx) / static_cast<float>(width);
                    bestY = static_cast<float>(cy) / static_cast<float>(height);
                }
            }
        }
    }

    if (bestScore > 0.0f) {
        out[0] = 1.0f;
        out[1] = bestX;
        out[2] = bestY;
    }

    env->SetFloatArrayRegion(res, 0, 3, out);
    return res;
}

JNIEXPORT jfloatArray JNICALL
Java_com_dorian_drift_vision_DriftVision_nativeAnalyzeReel(
    JNIEnv* env,
    jobject,
    jobject byteBuffer,
    jint width,
    jint height,
    jint rowStride,
    jint pxStride,
    jfloat roiL,
    jfloat roiT,
    jfloat roiR,
    jfloat roiB,
    jint lastLockedY,
    jint fishColorRgb,
    jint fishTol,
    jint whiteTol,
    jint arrowTol,
    jfloat lastKnownBarWidth
) {
    // out[0] = active (0/1)
    // out[1] = fishX (0..1)
    // out[2] = barLeft (0..1)
    // out[3] = barRight (0..1)
    // out[4] = barCenter (0..1)
    // out[5] = barWidth (0..1)
    // out[6] = barMode (0=WHITE, 1=ARROW_LEFT, 2=ARROW_RIGHT)
    // out[7] = fishColorMatched (0/1)
    // out[8] = trackWidthRatio (0..1)
    // out[9] = lockedRowY
    jfloat out[10] = { 0.0f, 0.5f, 0.35f, 0.65f, 0.5f, lastKnownBarWidth, 0.0f, 0.0f, 0.0f, -1.0f };
    jfloatArray res = env->NewFloatArray(10);

    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(byteBuffer));
    jlong cap = env->GetDirectBufferCapacity(byteBuffer);
    if (!base || cap <= 0 || width < 64 || height < 64) {
        env->SetFloatArrayRegion(res, 0, 10, out);
        return res;
    }

    int x0 = clamp_int(static_cast<int>(roiL * width), 0, width - 1);
    int x1 = clamp_int(static_cast<int>(roiR * width), x0 + 32, width);
    int y0 = clamp_int(static_cast<int>(roiT * height), 5, height - 6);
    int y1 = clamp_int(static_cast<int>(roiB * height), y0 + 10, height - 5);
    int roiLen = x1 - x0;
    if (roiLen < 40) {
        env->SetFloatArrayRegion(res, 0, 10, out);
        return res;
    }

    int fishR = (fishColorRgb >> 16) & 0xFF;
    int fishG = (fishColorRgb >> 8) & 0xFF;
    int fishB = fishColorRgb & 0xFF;
    bool useDefaultVariants = ((fishColorRgb & 0xFFFFFF) == 0x434B5B);

    int bestRow = -1;
    int bestScore = 0;
    if (lastLockedY >= y0 && lastLockedY <= y1) {
        for (int dy = -4; dy <= 4; dy += 2) {
            int r = clamp_int(lastLockedY + dy, y0, y1);
            int s = score_reel_row(
                base, cap, rowStride, pxStride, x0, roiLen, r, height,
                fishR, fishG, fishB, fishTol, useDefaultVariants, whiteTol, arrowTol
            );
            if (s > bestScore) {
                bestScore = s;
                bestRow = r;
            }
        }
    }

    if (bestRow < 0) {
        for (int r = y0; r <= y1; r += 2) {
            int s = score_reel_row(
                base, cap, rowStride, pxStride, x0, roiLen, r, height,
                fishR, fishG, fishB, fishTol, useDefaultVariants, whiteTol, arrowTol
            );
            if (s > bestScore) {
                bestScore = s;
                bestRow = r;
            }
        }
    }

    if (bestRow < 0) {
        env->SetFloatArrayRegion(res, 0, 10, out);
        return res;
    }

    std::vector<int> avgR(static_cast<size_t>(roiLen), 0);
    std::vector<int> avgG(static_cast<size_t>(roiLen), 0);
    std::vector<int> avgB(static_cast<size_t>(roiLen), 0);
    std::vector<int> luma(static_cast<size_t>(roiLen), 0);
    std::vector<int> sat(static_cast<size_t>(roiLen), 0);
    std::vector<uint8_t> fishHits(static_cast<size_t>(roiLen), 0);
    std::vector<uint8_t> whiteHits(static_cast<size_t>(roiLen), 0);
    std::vector<uint8_t> arrowHits(static_cast<size_t>(roiLen), 0);

    int sampleRows[5] = {
        clamp_int(bestRow - 4, 0, height - 1),
        clamp_int(bestRow - 2, 0, height - 1),
        bestRow,
        clamp_int(bestRow + 2, 0, height - 1),
        clamp_int(bestRow + 4, 0, height - 1)
    };

    for (int i = 0; i < roiLen; ++i) {
        int px = x0 + i;
        int rSum = 0, gSum = 0, bSum = 0, lSum = 0, sSum = 0;
        uint8_t fh = 0, wh = 0, ah = 0;
        for (int k = 0; k < 5; ++k) {
            int r = 0, g = 0, b = 0;
            sample_rgb(base, cap, rowStride, pxStride, px, sampleRows[k], r, g, b);
            int maxC = std::max(r, std::max(g, b));
            int minC = std::min(r, std::min(g, b));
            rSum += r;
            gSum += g;
            bSum += b;
            lSum += (r + g + b) / 3;
            sSum += (maxC - minC);

            if (is_fish_color(r, g, b, fishR, fishG, fishB, fishTol, useDefaultVariants)) fh++;
            if (is_white_bar_color(r, g, b, whiteTol)) wh++;
            if (is_arrow_color(r, g, b, arrowTol)) ah++;
        }
        avgR[static_cast<size_t>(i)] = rSum / 5;
        avgG[static_cast<size_t>(i)] = gSum / 5;
        avgB[static_cast<size_t>(i)] = bSum / 5;
        luma[static_cast<size_t>(i)] = lSum / 5;
        sat[static_cast<size_t>(i)] = sSum / 5;
        fishHits[static_cast<size_t>(i)] = fh;
        whiteHits[static_cast<size_t>(i)] = wh;
        arrowHits[static_cast<size_t>(i)] = ah;
    }

    // 1) Measure White Catch Bar (#FFFFFF) with fish-line gap bridging
    int maxBridgeGap = clamp_int(roiLen / 22, 6, 26);
    int bestBarStart = -1;
    int bestBarEnd = -1;
    int bestBarSpan = 0;

    int curStart = -1;
    int curLastWhite = -1;
    int gapLen = 0;

    for (int i = 0; i < roiLen; ++i) {
        bool isWhite = (whiteHits[static_cast<size_t>(i)] >= 3);
        if (isWhite) {
            if (curStart == -1) curStart = i;
            curLastWhite = i;
            gapLen = 0;
            int span = curLastWhite - curStart + 1;
            if (span > bestBarSpan) {
                bestBarSpan = span;
                bestBarStart = curStart;
                bestBarEnd = curLastWhite;
            }
        } else if (curStart != -1) {
            gapLen++;
            if (gapLen > maxBridgeGap) {
                curStart = -1;
                curLastWhite = -1;
                gapLen = 0;
            }
        }
    }

    int minBarPx = std::max(8, static_cast<int>(roiLen * 0.055f));
    int maxBarPx = static_cast<int>(roiLen * 0.88f);
    bool hasWhiteBar = (bestBarStart >= 0 && bestBarSpan >= minBarPx && bestBarSpan <= maxBarPx);

    // 2) Measure Moving Arrow / Grey Bar cluster (#848587 / #787773)
    int bestArrowStart = -1;
    int bestArrowEnd = -1;
    int bestArrowScore = 0;
    {
        int aStart = -1;
        int aScore = 0;
        int aGap = 0;
        for (int i = 0; i < roiLen; ++i) {
            if (arrowHits[static_cast<size_t>(i)] >= 2) {
                if (aStart == -1) {
                    aStart = i;
                    aScore = 0;
                }
                aScore += arrowHits[static_cast<size_t>(i)];
                aGap = 0;
                if (aScore > bestArrowScore) {
                    bestArrowScore = aScore;
                    bestArrowStart = aStart;
                    bestArrowEnd = i;
                }
            } else if (aStart != -1) {
                aGap++;
                if (aGap > 10) {
                    aStart = -1;
                    aScore = 0;
                    aGap = 0;
                }
            }
        }
    }
    bool hasArrow = (bestArrowStart >= 0 && bestArrowScore >= 8);

    // 3) Measure Exact Fish RGB Color cluster (#434B5B + variants)
    float colorFishIdx = -1.0f;
    float bestFishClusterScore = 0.0f;
    {
        int fStart = -1;
        int fSum = 0;
        int fGap = 0;
        for (int i = 0; i <= roiLen; ++i) {
            bool isF = (i < roiLen && fishHits[static_cast<size_t>(i)] >= 2);
            if (isF) {
                if (fStart == -1) {
                    fStart = i;
                    fSum = 0;
                }
                fSum += fishHits[static_cast<size_t>(i)];
                fGap = 0;
            } else if (fStart != -1) {
                fGap++;
                if (fGap > 2 || i == roiLen) {
                    int fEnd = i - fGap;
                    int fW = fEnd - fStart + 1;
                    if (fW >= 1 && fW <= std::max(28, roiLen / 16)) {
                        float score = static_cast<float>(fSum) * 2.0f - std::abs(fW - 7) * 0.4f;
                        if (score > bestFishClusterScore) {
                            bestFishClusterScore = score;
                            colorFishIdx = (fStart + fEnd) * 0.5f;
                        }
                    }
                    fStart = -1;
                    fSum = 0;
                    fGap = 0;
                }
            }
        }
    }

    // Require either a valid white bar OR (exact fish color + moving arrow)
    if (!hasWhiteBar && !(colorFishIdx >= 0.0f && hasArrow)) {
        env->SetFloatArrayRegion(res, 0, 10, out);
        return res;
    }

    // 4) Resolve Exact Track Bounds (sample Fisch track interior RGB adjacent to bar/arrow)
    int anchorL = hasWhiteBar ? bestBarStart : bestArrowStart;
    int anchorR = hasWhiteBar ? bestBarEnd : bestArrowEnd;

    int bgR = 30, bgG = 32, bgB = 38;
    int bgCount = 0;
    long long bgRSum = 0, bgGSum = 0, bgBSum = 0;
    auto collectBg = [&](int idx) {
        if (idx < 0 || idx >= roiLen) return;
        if (whiteHits[static_cast<size_t>(idx)] >= 2 ||
            fishHits[static_cast<size_t>(idx)] >= 2 ||
            arrowHits[static_cast<size_t>(idx)] >= 2) return;
        if (sat[static_cast<size_t>(idx)] < 35 && luma[static_cast<size_t>(idx)] >= 10 && luma[static_cast<size_t>(idx)] < 70) {
            bgRSum += avgR[static_cast<size_t>(idx)];
            bgGSum += avgG[static_cast<size_t>(idx)];
            bgBSum += avgB[static_cast<size_t>(idx)];
            bgCount++;
        }
    };
    for (int d = 8; d <= 36; d += 2) {
        collectBg(anchorL - d);
        collectBg(anchorR + d);
    }
    if (!hasWhiteBar && colorFishIdx >= 0.0f) {
        int fi = static_cast<int>(colorFishIdx);
        for (int d = 8; d <= 44; d += 2) {
            collectBg(fi - d);
            collectBg(fi + d);
        }
    }
    if (bgCount >= 3) {
        bgR = static_cast<int>(bgRSum / bgCount);
        bgG = static_cast<int>(bgGSum / bgCount);
        bgB = static_cast<int>(bgBSum / bgCount);
    }

    auto isTrackCol = [&](int idx) -> bool {
        size_t u = static_cast<size_t>(idx);
        if (whiteHits[u] >= 2 || fishHits[u] >= 2 || arrowHits[u] >= 2) return true;
        if (bgCount >= 3) {
            // Exact track interior RGB match (also allow dimmed off-fish bar ~#545861 when neutral)
            if (match_rgb(avgR[u], avgG[u], avgB[u], bgR, bgG, bgB, 10)) return true;
            if (!hasWhiteBar && sat[u] < 24 && luma[u] >= 65 && luma[u] <= 125) return true;
            return false;
        }
        return (sat[u] < 35 && luma[u] <= 235);
    };

    int trackStart = anchorL;
    int nonTrackCount = 0;
    for (int i = anchorL - 1; i >= 0; --i) {
        if (isTrackCol(i)) {
            trackStart = i;
            nonTrackCount = 0;
        } else {
            nonTrackCount++;
            if (nonTrackCount > 8) break;
        }
    }

    int trackEnd = anchorR;
    nonTrackCount = 0;
    for (int i = anchorR + 1; i < roiLen; ++i) {
        if (isTrackCol(i)) {
            trackEnd = i;
            nonTrackCount = 0;
        } else {
            nonTrackCount++;
            if (nonTrackCount > 8) break;
        }
    }

    int trackSpan = trackEnd - trackStart + 1;
    if (trackSpan < static_cast<int>(roiLen * 0.45f)) {
        trackStart = 0;
        trackEnd = roiLen - 1;
        trackSpan = roiLen;
    }

    // 5) Resolve Fish Position (Priority 1: exact RGB fish color, Priority 2: white-bar notch, Priority 3: dark marker)
    float fishNorm = 0.5f;
    bool fishColorMatched = false;
    bool fishFound = false;

    if (colorFishIdx >= static_cast<float>(trackStart - 4) && colorFishIdx <= static_cast<float>(trackEnd + 4)) {
        fishNorm = clamp_float((colorFishIdx - trackStart) / static_cast<float>(trackSpan), 0.0f, 1.0f);
        fishColorMatched = true;
        fishFound = true;
    }

    if (!fishFound && hasWhiteBar) {
        int bestDipScore = 0;
        float bestDipIdx = -1.0f;
        for (int i = bestBarStart + 2; i <= bestBarEnd - 2; ++i) {
            int l = luma[static_cast<size_t>(i)];
            int leftRef = luma[static_cast<size_t>(std::max(bestBarStart, i - 5))];
            int rightRef = luma[static_cast<size_t>(std::min(bestBarEnd, i + 5))];
            int surround = (leftRef + rightRef) / 2;
            int dip = surround - l;
            if (dip >= 48 && l < 175) {
                if (dip > bestDipScore) {
                    bestDipScore = dip;
                    bestDipIdx = static_cast<float>(i);
                }
            }
        }
        if (bestDipIdx >= 0.0f) {
            fishNorm = clamp_float((bestDipIdx - trackStart) / static_cast<float>(trackSpan), 0.0f, 1.0f);
            fishFound = true;
        }
    }

    if (!fishFound) {
        int margin = std::max(4, static_cast<int>(trackSpan * 0.03f));
        int scanL = trackStart + margin;
        int scanR = trackEnd - margin;
        int darkest = 255;
        for (int i = scanL; i <= scanR; ++i) {
            if (luma[static_cast<size_t>(i)] < darkest) darkest = luma[static_cast<size_t>(i)];
        }
        if (darkest <= 112) {
            int thresh = std::min(120, darkest + 24);
            float bestRunCenter = -1.0f;
            float bestRunScore = -1.0f;
            int runStart = -1;
            for (int i = scanL; i <= scanR + 1; ++i) {
                bool isDark = (i <= scanR && luma[static_cast<size_t>(i)] <= thresh);
                if (isDark) {
                    if (runStart == -1) runStart = i;
                } else if (runStart != -1) {
                    int runEnd = i - 1;
                    int runW = runEnd - runStart + 1;
                    if (runW >= 1 && runW <= 26) {
                        int minL = 255;
                        for (int k = runStart; k <= runEnd; ++k) {
                            if (luma[static_cast<size_t>(k)] < minL) minL = luma[static_cast<size_t>(k)];
                        }
                        int leftL = luma[static_cast<size_t>(std::max(trackStart, runStart - 3))];
                        int rightL = luma[static_cast<size_t>(std::min(trackEnd, runEnd + 3))];
                        float score = static_cast<float>(255 - minL) + static_cast<float>((leftL - minL) + (rightL - minL)) * 0.65f;
                        if (score > bestRunScore) {
                            bestRunScore = score;
                            bestRunCenter = (runStart + runEnd) * 0.5f;
                        }
                    }
                    runStart = -1;
                }
            }
            if (bestRunCenter >= 0.0f) {
                fishNorm = clamp_float((bestRunCenter - trackStart) / static_cast<float>(trackSpan), 0.0f, 1.0f);
                fishFound = true;
            }
        }
    }

    // 6) Resolve Bar Left, Bar Right, Bar Center, Bar Width & Bar Mode (White vs Arrow Left/Right)
    float barLeftNorm = 0.35f;
    float barRightNorm = 0.65f;
    float barCenterNorm = 0.50f;
    float barWidthNorm = clamp_float(lastKnownBarWidth, 0.08f, 0.85f);
    float barMode = 0.0f; // 0 = WHITE, 1 = ARROW_LEFT, 2 = ARROW_RIGHT

    if (hasWhiteBar) {
        barLeftNorm = clamp_float(static_cast<float>(bestBarStart - trackStart) / static_cast<float>(trackSpan), 0.0f, 1.0f);
        barRightNorm = clamp_float(static_cast<float>(bestBarEnd - trackStart) / static_cast<float>(trackSpan), 0.0f, 1.0f);
        barCenterNorm = (barLeftNorm + barRightNorm) * 0.5f;
        barWidthNorm = clamp_float(static_cast<float>(bestBarSpan) / static_cast<float>(trackSpan), 0.06f, 0.88f);
        barMode = 0.0f;
        if (!fishFound) fishNorm = barCenterNorm;
    } else {
        float arrowCenterNorm = clamp_float(
            (static_cast<float>(bestArrowStart + bestArrowEnd) * 0.5f - trackStart) / static_cast<float>(trackSpan),
            0.0f, 1.0f
        );
        barCenterNorm = arrowCenterNorm;
        barLeftNorm = clamp_float(barCenterNorm - barWidthNorm * 0.5f, 0.0f, 1.0f);
        barRightNorm = clamp_float(barCenterNorm + barWidthNorm * 0.5f, 0.0f, 1.0f);
        barMode = (arrowCenterNorm > fishNorm) ? 1.0f : 2.0f;
    }

    out[0] = 1.0f;
    out[1] = fishNorm;
    out[2] = barLeftNorm;
    out[3] = barRightNorm;
    out[4] = barCenterNorm;
    out[5] = barWidthNorm;
    out[6] = barMode;
    out[7] = fishColorMatched ? 1.0f : 0.0f;
    out[8] = static_cast<float>(trackSpan) / static_cast<float>(width);
    out[9] = static_cast<float>(bestRow);

    env->SetFloatArrayRegion(res, 0, 10, out);
    return res;
}

JNIEXPORT jfloatArray JNICALL
Java_com_dorian_drift_vision_DriftVision_nativeDetectHotbar(
    JNIEnv* env,
    jobject,
    jobject byteBuffer,
    jint width,
    jint height,
    jint rowStride,
    jint pxStride,
    jint targetSlot,
    jfloat fallbackX,
    jfloat fallbackY,
    jboolean autoDetect
) {
    jfloat out[4] = { 0.0f, fallbackX, fallbackY, 0.0f };
    jfloatArray res = env->NewFloatArray(4);

    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(byteBuffer));
    jlong cap = env->GetDirectBufferCapacity(byteBuffer);
    if (!base || cap <= 0 || width < 64 || height < 64) {
        env->SetFloatArrayRegion(res, 0, 4, out);
        return res;
    }

    float chosenX = fallbackX;
    float chosenY = fallbackY;

    if (autoDetect) {
        int scanY = clamp_int(static_cast<int>(height * 0.91f), 10, height - 10);
        int xStart = static_cast<int>(width * 0.16f);
        int xEnd = static_cast<int>(width * 0.86f);
        int minSlotW = static_cast<int>(width * 0.042f);
        int maxSlotW = static_cast<int>(width * 0.088f);

        struct SlotBox { int left; int right; };
        std::vector<SlotBox> slots;

        int runL = -1;
        int brightGap = 0;
        for (int x = xStart; x <= xEnd; x += 2) {
            int l1 = 0, s1 = 0, l2 = 0, s2 = 0;
            sample_luma_sat(base, cap, rowStride, pxStride, x, scanY - 8, l1, s1);
            sample_luma_sat(base, cap, rowStride, pxStride, x, scanY + 8, l2, s2);
            bool darkNeutral = ((l1 < 95 && s1 < 42) || (l2 < 95 && s2 < 42));
            if (darkNeutral) {
                if (runL == -1) runL = x;
                brightGap = 0;
            } else if (runL != -1) {
                brightGap += 2;
                if (brightGap >= 4) {
                    int runR = x - brightGap;
                    int wBox = runR - runL;
                    if (wBox >= minSlotW && wBox <= maxSlotW) {
                        slots.push_back({ runL, runR });
                    }
                    runL = -1;
                    brightGap = 0;
                }
            }
        }
        if (runL != -1) {
            int wBox = xEnd - runL;
            if (wBox >= minSlotW && wBox <= maxSlotW) {
                slots.push_back({ runL, xEnd });
            }
        }

        if (slots.size() >= 3) {
            int idx = clamp_int(targetSlot - 1, 0, static_cast<int>(slots.size()) - 1);
            float cx = (slots[static_cast<size_t>(idx)].left + slots[static_cast<size_t>(idx)].right) * 0.5f;
            chosenX = clamp_float(cx / static_cast<float>(width), 0.05f, 0.95f);
            chosenY = 0.91f;
            out[0] = 1.0f;
        }
    }

    int cxPx = clamp_int(static_cast<int>(chosenX * width), 20, width - 21);
    int cyPx = clamp_int(static_cast<int>(chosenY * height), 20, height - 21);
    int halfBox = clamp_int(static_cast<int>(height * 0.056f), 18, 84);

    int topMinY = std::max(0, cyPx - halfBox - 8);
    int topMaxY = std::min(height - 1, cyPx - halfBox + 8);
    int leftX = std::max(0, cxPx - halfBox + 8);
    int rightX = std::min(width - 1, cxPx + halfBox - 8);

    int brightHits = 0;
    int samples = 0;
    for (int x = leftX; x <= rightX; x += 4) {
        samples++;
        int bestL = 0;
        for (int y = topMinY; y <= topMaxY; y += 2) {
            int l = 0, s = 0;
            sample_luma_sat(base, cap, rowStride, pxStride, x, y, l, s);
            if (l > bestL && s < 42) bestL = l;
        }
        if (bestL >= 220) brightHits++;
    }

    bool equipped = (samples > 0 && static_cast<float>(brightHits) / static_cast<float>(samples) >= 0.52f);

    out[1] = chosenX;
    out[2] = chosenY;
    out[3] = equipped ? 1.0f : 0.0f;

    env->SetFloatArrayRegion(res, 0, 4, out);
    return res;
}

} // extern "C"
