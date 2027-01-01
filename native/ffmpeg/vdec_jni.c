// One H.264 or HEVC keyframe decoded in software and drawn small into a Surface, for the scrub pictures on a TV whose
// hardware video decoders are all busy with playback (or cannot do it). The colours are left in their own transfer
// (an HDR frame stays PQ or HLG): the app's shader tones them, as it does for the TV's own decoders.
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/pixdesc.h>
#include <string.h>

typedef struct {
  AVCodecContext *ctx;
  AVPacket *pkt;
  AVFrame *frame;
} Vdec;

static void vdec_free(Vdec *d) {
  if (!d) return;
  avcodec_free_context(&d->ctx);
  av_packet_free(&d->pkt);
  av_frame_free(&d->frame);
  av_free(d);
}

JNIEXPORT jlong JNICALL Java_dev_icaruslab_marquee_marquee_SoftVideo_open(JNIEnv *env, jobject thiz, jboolean hevc) {
  const AVCodec *codec = avcodec_find_decoder(hevc ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264);
  if (!codec) return 0;
  Vdec *d = av_mallocz(sizeof(Vdec));
  if (!d) return 0;
  d->ctx = avcodec_alloc_context3(codec);
  d->pkt = av_packet_alloc();
  d->frame = av_frame_alloc();
  // one thread: playback keeps the other cores
  if (d->ctx) d->ctx->thread_count = 1;
  if (!d->ctx || !d->pkt || !d->frame || avcodec_open2(d->ctx, codec, NULL) < 0) { vdec_free(d); return 0; }
  return (jlong)(intptr_t)d;
}

JNIEXPORT void JNICALL Java_dev_icaruslab_marquee_marquee_SoftVideo_close(JNIEnv *env, jobject thiz, jlong handle) {
  vdec_free((Vdec *)(intptr_t)handle);
}

// The mean of the samples in [x0, x1) x [y0, y1) of a plane, as 0..1023
static int area(const AVFrame *f, int plane, int x0, int x1, int y0, int y1, int depth) {
  unsigned sum = 0;
  int n = 0;
  if (x1 <= x0) x1 = x0 + 1;
  if (y1 <= y0) y1 = y0 + 1;
  for (int y = y0; y < y1; y++) {
    const uint8_t *row = f->data[plane] + (ptrdiff_t)y * f->linesize[plane];
    for (int x = x0; x < x1; x++, n++) sum += depth > 8 ? ((const uint16_t *)row)[x] : row[x];
  }
  int v = sum / n;
  return depth > 8 ? v >> (depth - 10) : v << 2;
}

static uint8_t clip(float v) { return v <= 0 ? 0 : v >= 255 ? 255 : (uint8_t)(v + 0.5f); }

static int draw(const AVFrame *f, ANativeWindow *win, int w, int h) {
  const AVPixFmtDescriptor *p = av_pix_fmt_desc_get(f->format);
  // planar YUV only (every H.264 and HEVC profile a film uses)
  if (!p || (p->flags & AV_PIX_FMT_FLAG_RGB) || p->nb_components < 3 || p->comp[1].plane != 1) return 0;
  int depth = p->comp[0].depth;
  int cw = -((-f->width) >> p->log2_chroma_w), ch = -((-f->height) >> p->log2_chroma_h);
  int full = f->color_range == AVCOL_RANGE_JPEG;
  // the stream's own matrix; unsaid: BT.709 for HD, BT.601 below it
  float kr = 0.2126f, kb = 0.0722f;
  if (f->colorspace == AVCOL_SPC_BT2020_NCL || f->colorspace == AVCOL_SPC_BT2020_CL) { kr = 0.2627f; kb = 0.0593f; }
  else if (f->colorspace == AVCOL_SPC_BT470BG || f->colorspace == AVCOL_SPC_SMPTE170M ||
           (f->colorspace == AVCOL_SPC_UNSPECIFIED && f->height < 720)) { kr = 0.299f; kb = 0.114f; }
  float kg = 1 - kr - kb;
  float yOff = full ? 0 : 64, yMul = 255.0f / (full ? 1023 : 876), cMul = 255.0f / (full ? 1023 : 896);
  ANativeWindow_Buffer out;
  if (ANativeWindow_setBuffersGeometry(win, w, h, WINDOW_FORMAT_RGBA_8888) != 0 || ANativeWindow_lock(win, &out, NULL) != 0) return 0;
  for (int j = 0; j < h; j++) {
    uint8_t *to = (uint8_t *)out.bits + (ptrdiff_t)j * out.stride * 4;
    int y0 = j * f->height / h, y1 = (j + 1) * f->height / h;
    int v0 = j * ch / h, v1 = (j + 1) * ch / h;
    for (int i = 0; i < w; i++, to += 4) {
      int u0 = i * cw / w, u1 = (i + 1) * cw / w;
      float y = (area(f, 0, i * f->width / w, (i + 1) * f->width / w, y0, y1, depth) - yOff) * yMul;
      float cb = (area(f, 1, u0, u1, v0, v1, depth) - 512) * cMul;
      float cr = (area(f, 2, u0, u1, v0, v1, depth) - 512) * cMul;
      to[0] = clip(y + 2 * (1 - kr) * cr);
      to[1] = clip(y - 2 * kb * (1 - kb) / kg * cb - 2 * kr * (1 - kr) / kg * cr);
      to[2] = clip(y + 2 * (1 - kb) * cb);
      to[3] = 255;
    }
  }
  return ANativeWindow_unlockAndPost(win) == 0;
}

// Decodes the keyframe in data[0, size) (Annex B, its parameter sets first) and draws it w x h into the surface.
// The frame's transfer (AVColorTransferCharacteristic) when drawn; -1 when no picture came of it.
JNIEXPORT jint JNICALL Java_dev_icaruslab_marquee_marquee_SoftVideo_decode(JNIEnv *env, jobject thiz, jlong handle, jobject data,
                                                                        jint size, jobject surface, jint w, jint h) {
  Vdec *d = (Vdec *)(intptr_t)handle;
  const uint8_t *in = (*env)->GetDirectBufferAddress(env, data);
  if (!d || !in || size <= 0 || av_new_packet(d->pkt, size) < 0) return -1;
  memcpy(d->pkt->data, in, size);
  int sent = avcodec_send_packet(d->ctx, d->pkt);
  av_packet_unref(d->pkt);
  // end of stream, so the decoder gives the one picture up at once
  if (sent >= 0) avcodec_send_packet(d->ctx, NULL);
  int result = -1;
  if (sent >= 0 && avcodec_receive_frame(d->ctx, d->frame) >= 0) {
    ANativeWindow *win = ANativeWindow_fromSurface(env, surface);
    if (win) {
      if (draw(d->frame, win, w, h)) result = d->frame->color_trc;
      ANativeWindow_release(win);
    }
    av_frame_unref(d->frame);
  }
  avcodec_flush_buffers(d->ctx);
  return result;
}
