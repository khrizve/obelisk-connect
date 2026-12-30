#include "h264decoder.h"

#include <QDebug>

#ifdef OBELISK_HAS_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
#include <libavutil/imgutils.h>
}
#endif

H264Decoder::H264Decoder() = default;

H264Decoder::~H264Decoder()
{
    cleanup();
}

bool H264Decoder::isAvailable()
{
#ifdef OBELISK_HAS_FFMPEG
    return true;
#else
    return false;
#endif
}

bool H264Decoder::init()
{
#ifdef OBELISK_HAS_FFMPEG
    cleanup();

    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
    if (!codec) {
        qWarning() << "H264Decoder: AV_CODEC_ID_H264 decoder not found";
        return false;
    }

    m_ctx = avcodec_alloc_context3(codec);
    if (!m_ctx)
        return false;

    m_ctx->flags |= AV_CODEC_FLAG_LOW_DELAY;
    m_ctx->flags2 |= AV_CODEC_FLAG2_FAST;
    // Slice threading keeps latency at 0 frames; NEVER use FF_THREAD_FRAME here.
    m_ctx->thread_type = FF_THREAD_SLICE;
    m_ctx->thread_count = 2;

    if (avcodec_open2(m_ctx, codec, nullptr) < 0) {
        qWarning() << "H264Decoder: avcodec_open2 failed";
        cleanup();
        return false;
    }

    m_pkt = av_packet_alloc();
    m_frame = av_frame_alloc();
    m_tmpFrame = av_frame_alloc();
    if (!m_pkt || !m_frame || !m_tmpFrame) {
        cleanup();
        return false;
    }

    m_loggedFirstFrame = false;
    return true;
#else
    return false;
#endif
}

bool H264Decoder::decode(const uint8_t *data, int size, QImage &outImage)
{
#ifdef OBELISK_HAS_FFMPEG
    if (!m_ctx || !m_pkt || !m_frame || !data || size <= 0)
        return false;

    m_pkt->data = const_cast<uint8_t *>(data);
    m_pkt->size = size;

    const int sendRes = avcodec_send_packet(m_ctx, m_pkt);
    m_pkt->data = nullptr;
    m_pkt->size = 0;

    if (sendRes < 0 && sendRes != AVERROR(EAGAIN)) {
        return false;
    }

    bool gotFrame = false;
    while (avcodec_receive_frame(m_ctx, m_tmpFrame) == 0) {
        // avcodec_receive_frame() unrefs its target before returning EAGAIN on
        // the trailing iteration, so keep the latest valid picture in m_frame.
        av_frame_unref(m_frame);
        av_frame_move_ref(m_frame, m_tmpFrame);
        gotFrame = true;
    }
    if (!gotFrame)
        return false;

    const int w = m_frame->width;
    const int h = m_frame->height;
    const int srcFmt = m_frame->format;
    if (w <= 0 || h <= 0 || srcFmt < 0) {
        av_frame_unref(m_frame);
        return false;
    }

    if (!m_loggedFirstFrame) {
        m_loggedFirstFrame = true;
        qInfo() << "H264Decoder: decoded first frame" << w << "x" << h << "fmt=" << srcFmt;
    }

    m_sws = sws_getCachedContext(
        m_sws,
        w, h, static_cast<AVPixelFormat>(srcFmt),
        w, h, AV_PIX_FMT_BGRA,
        SWS_FAST_BILINEAR, nullptr, nullptr, nullptr
    );
    if (!m_sws) {
        av_frame_unref(m_frame);
        return false;
    }

    m_swsWidth = w;
    m_swsHeight = h;
    m_swsSrcFmt = srcFmt;

    // On little-endian CPUs, Qt's Format_RGB32 is [B, G, R, 0xFF] == AV_PIX_FMT_BGRA.
    QImage img(w, h, QImage::Format_RGB32);
    uint8_t *dstData[4] = { img.bits(), nullptr, nullptr, nullptr };
    int dstLinesize[4] = { static_cast<int>(img.bytesPerLine()), 0, 0, 0 };

    sws_scale(
        m_sws,
        m_frame->data, m_frame->linesize,
        0, h,
        dstData, dstLinesize
    );

    av_frame_unref(m_frame);
    outImage = std::move(img);
    return true;
#else
    Q_UNUSED(data);
    Q_UNUSED(size);
    Q_UNUSED(outImage);
    return false;
#endif
}

void H264Decoder::reset()
{
#ifdef OBELISK_HAS_FFMPEG
    if (m_ctx)
        avcodec_flush_buffers(m_ctx);
#endif
}

void H264Decoder::cleanup()
{
#ifdef OBELISK_HAS_FFMPEG
    if (m_sws) {
        sws_freeContext(m_sws);
        m_sws = nullptr;
    }
    if (m_tmpFrame) {
        av_frame_free(&m_tmpFrame);
        m_tmpFrame = nullptr;
    }
    if (m_frame) {
        av_frame_free(&m_frame);
        m_frame = nullptr;
    }
    if (m_pkt) {
        av_packet_free(&m_pkt);
        m_pkt = nullptr;
    }
    if (m_ctx) {
        avcodec_free_context(&m_ctx);
        m_ctx = nullptr;
    }
    m_swsWidth = 0;
    m_swsHeight = 0;
    m_swsSrcFmt = -1;
#endif
}
