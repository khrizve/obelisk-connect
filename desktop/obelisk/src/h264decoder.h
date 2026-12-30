#pragma once

#include <QImage>
#include <cstdint>

struct AVCodecContext;
struct AVPacket;
struct AVFrame;
struct SwsContext;

/// Low-latency, zero-pipeline-lag H.264 Annex-B decoder backed by FFmpeg
/// (libavcodec + libswscale). Uses slice-level threading (never frame-level)
/// so frames come out immediately with no multi-frame buffering delay.
class H264Decoder
{
public:
    H264Decoder();
    ~H264Decoder();

    H264Decoder(const H264Decoder &) = delete;
    H264Decoder &operator=(const H264Decoder &) = delete;

    static bool isAvailable();

    bool init();
    bool decode(const uint8_t *data, int size, QImage &outImage);
    void reset();

private:
    void cleanup();

#ifdef OBELISK_HAS_FFMPEG
    AVCodecContext *m_ctx = nullptr;
    AVPacket *m_pkt = nullptr;
    AVFrame *m_frame = nullptr;
    AVFrame *m_tmpFrame = nullptr;
    SwsContext *m_sws = nullptr;
    int m_swsWidth = 0;
    int m_swsHeight = 0;
    int m_swsSrcFmt = -1;
    bool m_loggedFirstFrame = false;
#endif
};
