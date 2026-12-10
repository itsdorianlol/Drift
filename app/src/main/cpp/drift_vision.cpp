#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace {

inline int clamp_int(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline void sample_px(
    const uint8_t* base,
    jlong cap,
    int rowStride,
    int pxStride,
    int x,
    int y,
    int& luma,
    int& sat
) {
    jlong off = static_cast<jlong>(y) * rowStride + static_cast<jlong>(x) * pxStride;
    if (off < 0 || off + 2 >= cap) {
        luma = 0;
        sat = 255;
        return;
    }
    int r = base[off];
    int g = base[off + 1];
    int b = base[off + 2];
    int maxC = std::max(r, std::max(g, b));
    int minC = std::min(r, std::min(g, b));
    luma = (r + g + b) / 3;
    sat = maxC - minC;
}

int score_reel_row(
    const uint8_t* base,
    jlong cap,
    int rowStride,
    int pxStride,
    int x0,
    int trackLen,
    int row,
    int height
) {
    if (row < 4 || row >= height - 4) return 0;

    int whiteRun = 0;
    int maxWhiteRun = 0;
    int bestWhiteCenter = -1;
    int darkNeutralPx = 0;
    int totalWhitePx = 0;
    int gapCount = 0;
    const int maxGap = std::max(6, trackLen / 26);

    for (int i = 0; i < trackLen; i += 2) {
        int luma = 0, sat = 0;
        sample_px(base, cap, rowStride, pxStride, x0 + i, row, luma, sat);
        if (luma > 195 && sat < 48) {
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
            if (luma >= 15 && luma < 115 && sat < 55) {
                darkNeutralPx += 2;
            }
        }
    }

    int minBar = std::max(10, static_cast<int>(trackLen * 0.055f));
    int maxBar = static_cast<int>(trackLen * 0.80f);
    if (maxWhiteRun < minBar || maxWhiteRun > maxBar) return 0;
    if (darkNeutralPx < static_cast<int>(trackLen * 0.08f)) return 0;
    if (totalWhitePx > static_cast<int>(trackLen * 0.85f)) return 0;
    if (bestWhiteCenter < 0) return 0;

    int cx = x0 + clamp_int(bestWhiteCenter, 0, trackLen - 1);
    int lUp = 0, sUp = 0, lDn = 0, sDn = 0;
    sample_px(base, cap, rowStride, pxStride, cx, row - 4, lUp, sUp);
    sample_px(base, cap, rowStride, pxStride, cx, row + 4, lDn, sDn);
    if (!(lUp > 185 && sUp < 55 && lDn > 185 && sDn < 55)) return 0;

    return maxWhiteRun + darkNeutralPx;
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
            sample_px(base, cap, rowStride, pxStride, x, y, luma, sat);
            if (luma < 228 || sat > 24) continue;

            int left = x;
            int gap = 0;
            for (int sx = x - 2; sx >= std::max(x0, x - maxHalfW); sx -= 2) {
                int sl = 0, ss = 0;
                sample_px(base, cap, rowStride, pxStride, sx, y, sl, ss);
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
                sample_px(base, cap, rowStride, pxStride, sx, y, sl, ss);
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
                sample_px(base, cap, rowStride, pxStride, cx, sy, sl, ss);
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
                sample_px(base, cap, rowStride, pxStride, cx, sy, sl, ss);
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
                sample_px(base, cap, rowStride, pxStride, outPts[p][0], outPts[p][1], ol, os);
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
                    sample_px(base, cap, rowStride, pxStride, sx, sy, il, is);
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
    jint lastLockedY
) {
    jfloat out[7] = { 0.0f, 0.5f, 0.5f, 0.20f, roiL, roiR, -1.0f };
    jfloatArray res = env->NewFloatArray(7);

    const auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(byteBuffer));
    jlong cap = env->GetDirectBufferCapacity(byteBuffer);
    if (!base || cap <= 0 || width < 64 || height < 64) {
        env->SetFloatArrayRegion(res, 0, 7, out);
        return res;
    }

    int x0 = clamp_int(static_cast<int>(roiL * width), 0, width - 1);
    int x1 = clamp_int(static_cast<int>(roiR * width), x0 + 32, width);
    int y0 = clamp_int(static_cast<int>(roiT * height), 5, height - 6);
    int y1 = clamp_int(static_cast<int>(roiB * height), y0 + 10, height - 5);
    int roiLen = x1 - x0;
    if (roiLen < 40) {
        env->SetFloatArrayRegion(res, 0, 7, out);
        return res;
    }

    int bestRow = -1;
    int bestScore = 0;
    if (lastLockedY >= y0 && lastLockedY <= y1) {
        for (int dy = -2; dy <= 2; dy += 2) {
            int r = clamp_int(lastLockedY + dy, y0, y1);
            int s = score_reel_row(base, cap, rowStride, pxStride, x0, roiLen, r, height);
            if (s > bestScore) {
                bestScore = s;
                bestRow = r;
            }
        }
    }

    if (bestRow < 0) {
        for (int r = y0; r <= y1; r += 2) {
            int s = score_reel_row(base, cap, rowStride, pxStride, x0, roiLen, r, height);
            if (s > bestScore) {
                bestScore = s;
                bestRow = r;
            }
        }
    }

    if (bestRow < 0) {
        env->SetFloatArrayRegion(res, 0, 7, out);
        return res;
    }

    std::vector<int> luma(static_cast<size_t>(roiLen), 0);
    std::vector<int> sat(static_cast<size_t>(roiLen), 0);
    int sampleRows[5] = {
        clamp_int(bestRow - 4, 0, height - 1),
        clamp_int(bestRow - 2, 0, height - 1),
        bestRow,
        clamp_int(bestRow + 2, 0, height - 1),
        clamp_int(bestRow + 4, 0, height - 1)
    };

    for (int i = 0; i < roiLen; ++i) {
        int px = x0 + i;
        int lSum = 0, sSum = 0;
        for (int k = 0; k < 5; ++k) {
            int l = 0, s = 0;
            sample_px(base, cap, rowStride, pxStride, px, sampleRows[k], l, s);
            lSum += l;
            sSum += s;
        }
        luma[static_cast<size_t>(i)] = lSum / 5;
        sat[static_cast<size_t>(i)] = sSum / 5;
    }

    int maxBridgeGap = clamp_int(roiLen / 24, 5, 22);
    int bestBarStart = -1;
    int bestBarEnd = -1;
    int bestBarSpan = 0;

    int curStart = -1;
    int curLastWhite = -1;
    int gapLen = 0;

    for (int i = 0; i < roiLen; ++i) {
        bool isWhite = (luma[static_cast<size_t>(i)] > 192 && sat[static_cast<size_t>(i)] < 50);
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

    int minBarPx = std::max(8, static_cast<int>(roiLen * 0.05f));
    int maxBarPx = static_cast<int>(roiLen * 0.88f);
    if (bestBarStart < 0 || bestBarSpan < minBarPx || bestBarSpan > maxBarPx) {
        env->SetFloatArrayRegion(res, 0, 7, out);
        return res;
    }

    int trackStart = bestBarStart;
    int nonTrackCount = 0;
    for (int i = bestBarStart - 1; i >= 0; --i) {
        bool inTrack = (sat[static_cast<size_t>(i)] < 55 && luma[static_cast<size_t>(i)] <= 235);
        if (inTrack) {
            trackStart = i;
            nonTrackCount = 0;
        } else {
            nonTrackCount++;
            if (nonTrackCount > 6) break;
        }
    }

    int trackEnd = bestBarEnd;
    nonTrackCount = 0;
    for (int i = bestBarEnd + 1; i < roiLen; ++i) {
        bool inTrack = (sat[static_cast<size_t>(i)] < 55 && luma[static_cast<size_t>(i)] <= 235);
        if (inTrack) {
            trackEnd = i;
            nonTrackCount = 0;
        } else {
            nonTrackCount++;
            if (nonTrackCount > 6) break;
        }
    }

    int trackSpan = trackEnd - trackStart + 1;
    if (trackSpan < static_cast<int>(roiLen * 0.45f)) {
        trackStart = 0;
        trackEnd = roiLen - 1;
        trackSpan = roiLen;
    }

    float barCenterNorm = (static_cast<float>(bestBarStart + bestBarEnd) * 0.5f - trackStart) / static_cast<float>(trackSpan);
    barCenterNorm = std::max(0.0f, std::min(1.0f, barCenterNorm));
    float barWidthNorm = static_cast<float>(bestBarSpan) / static_cast<float>(trackSpan);
    barWidthNorm = std::max(0.05f, std::min(0.90f, barWidthNorm));

    float fishNorm = barCenterNorm;
    bool fishFound = false;

    int bestDipScore = 0;
    float bestDipIdx = -1.0f;
    for (int i = bestBarStart + 2; i <= bestBarEnd - 2; ++i) {
        int l = luma[static_cast<size_t>(i)];
        int leftRef = luma[static_cast<size_t>(std::max(bestBarStart, i - 5))];
        int rightRef = luma[static_cast<size_t>(std::min(bestBarEnd, i + 5))];
        int surround = (leftRef + rightRef) / 2;
        int dip = surround - l;
        if (dip >= 52 && l < 170) {
            if (dip > bestDipScore) {
                bestDipScore = dip;
                bestDipIdx = static_cast<float>(i);
            }
        }
    }

    if (bestDipIdx >= 0.0f) {
        fishNorm = (bestDipIdx - trackStart) / static_cast<float>(trackSpan);
        fishFound = true;
    }

    if (!fishFound) {
        int margin = std::max(4, static_cast<int>(trackSpan * 0.03f));
        int scanL = trackStart + margin;
        int scanR = trackEnd - margin;
        int darkest = 255;
        for (int i = scanL; i <= scanR; ++i) {
            if (luma[static_cast<size_t>(i)] < darkest) darkest = luma[static_cast<size_t>(i)];
        }

        if (darkest <= 108) {
            int thresh = std::min(115, darkest + 24);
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
                fishNorm = (bestRunCenter - trackStart) / static_cast<float>(trackSpan);
            }
        }
    }

    fishNorm = std::max(0.0f, std::min(1.0f, fishNorm));

    out[0] = 1.0f;
    out[1] = fishNorm;
    out[2] = barCenterNorm;
    out[3] = barWidthNorm;
    out[4] = static_cast<float>(x0 + trackStart) / static_cast<float>(width);
    out[5] = static_cast<float>(x0 + trackEnd) / static_cast<float>(width);
    out[6] = static_cast<float>(bestRow);

    env->SetFloatArrayRegion(res, 0, 7, out);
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
            sample_px(base, cap, rowStride, pxStride, x, scanY - 8, l1, s1);
            sample_px(base, cap, rowStride, pxStride, x, scanY + 8, l2, s2);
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
            chosenX = std::max(0.05f, std::min(0.95f, cx / static_cast<float>(width)));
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
            sample_px(base, cap, rowStride, pxStride, x, y, l, s);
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
