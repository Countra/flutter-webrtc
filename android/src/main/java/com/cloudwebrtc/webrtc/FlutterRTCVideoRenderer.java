package com.cloudwebrtc.webrtc;

import android.util.Log;

import com.cloudwebrtc.webrtc.utils.AnyThreadSink;
import com.cloudwebrtc.webrtc.utils.ConstraintsMap;
import com.cloudwebrtc.webrtc.utils.EglUtils;

import java.util.List;
import java.util.Objects;

import org.webrtc.EglBase;
import org.webrtc.EglRenderer;
import org.webrtc.MediaStream;
import org.webrtc.RendererCommon.RendererEvents;
import org.webrtc.VideoTrack;

import io.flutter.plugin.common.EventChannel;
import io.flutter.view.TextureRegistry;

public class FlutterRTCVideoRenderer implements EventChannel.StreamHandler {

    private static final String TAG = FlutterWebRTCPlugin.TAG;
    private final TextureRegistry.SurfaceProducer producer;
    private int id = -1;
    private String mediaStreamId;

    private String ownerTag;
    private volatile PresentedFrameGate presentation = new PresentedFrameGate();
    private EglRenderer.PresentedFrameListener presentationListener;

    private String binding;

    public void armPresentation(String revision, long timestamp, String expectedBinding) {
        if (!Objects.equals(binding, expectedBinding)) {
            throw new IllegalArgumentException("视频挂载已改变");
        }
        PresentedFrameGate current = presentation;
        publishPresentation(current, binding, current.arm(revision, timestamp));
    }

    private void publishPresentation(PresentedFrameGate source, String binding, PresentedFrameGate.Receipt receipt) {
        EventChannel.EventSink sink = eventSink;
        if (source != presentation || receipt == null || sink == null) return;
        ConstraintsMap params = new ConstraintsMap();
        params.putString("event", "didFramePresented");
        if (binding != null) params.putString("binding", binding);
        params.putString("revision", receipt.revision);
        params.putString("rtpTimestamp", Long.toString(receipt.timestamp));
        params.putInt("id", id);
        sink.success(params.toMap());
    }

    public void Dispose() {
        presentation.close();
        setVideoTrack(null);
        if (surfaceTextureRenderer != null) {
            surfaceTextureRenderer.release();
        }
        if (eventChannel != null)
            eventChannel.setStreamHandler(null);

        eventSink = null;
        producer.release();
    }

    /**
     * The {@code RendererEvents} which listens to rendering events reported by
     * {@link #surfaceTextureRenderer}.
     */
    private RendererEvents rendererEvents;

    private void publishFirstFrame(String binding, EventChannel.EventSink sink) {
        ConstraintsMap params = new ConstraintsMap();
        params.putString("event", "didFirstFrameRendered");
        if (binding != null) params.putString("binding", binding);
        params.putInt("id", id);
        sink.success(params.toMap());
    }

    private void listenRendererEvents(final String binding) {
        rendererEvents = new RendererEvents() {
            private int _rotation = -1;
            private int _width = 0, _height = 0;

            @Override
            public void onFirstFrameRendered() {
                // 此时帧刚交给渲染器。普通流保留原事件，严格挂载等待实际呈现。
                EventChannel.EventSink sink = eventSink;
                if (binding == null && sink != null) publishFirstFrame(null, sink);
            }

            @Override
            public void onFrameResolutionChanged(
                    int videoWidth, int videoHeight,
                    int rotation) {

                EventChannel.EventSink sink = eventSink;
                if (sink != null) {
                    if (_width != videoWidth || _height != videoHeight) {
                        ConstraintsMap params = new ConstraintsMap();
                        params.putString("event", "didTextureChangeVideoSize");
                        if (binding != null) params.putString("binding", binding);
                        params.putInt("id", id);
                        params.putDouble("width", (double) videoWidth);
                        params.putDouble("height", (double) videoHeight);
                        _width = videoWidth;
                        _height = videoHeight;
                        sink.success(params.toMap());
                    }

                    if (_rotation != rotation) {
                        ConstraintsMap params2 = new ConstraintsMap();
                        params2.putString("event", "didTextureChangeRotation");
                        if (binding != null) params2.putString("binding", binding);
                        params2.putInt("id", id);
                        params2.putInt("rotation", rotation);
                        _rotation = rotation;
                        sink.success(params2.toMap());
                    }
                }
            }
        };
    }

    private final SurfaceTextureRenderer surfaceTextureRenderer;

    /**
     * The {@code VideoTrack}, if any, rendered by this {@code FlutterRTCVideoRenderer}.
     */
    private VideoTrack videoTrack;
    private String videoTrackId;

    EventChannel eventChannel;
    volatile EventChannel.EventSink eventSink;

    public FlutterRTCVideoRenderer(TextureRegistry.SurfaceProducer producer) {
        this.surfaceTextureRenderer = new SurfaceTextureRenderer("");
        listenRendererEvents(null);
        surfaceTextureRenderer.init(EglUtils.getRootEglBaseContext(), rendererEvents);
        surfaceTextureRenderer.surfaceCreated(producer);

        this.eventSink = null;
        this.producer = producer;
        this.ownerTag = null;
    }

    public void setEventChannel(EventChannel eventChannel) {
        this.eventChannel = eventChannel;
    }

    public void setId(int id) {
        this.id = id;
    }

    @Override
    public void onListen(Object o, EventChannel.EventSink sink) {
        eventSink = new AnyThreadSink(sink);
    }

    @Override
    public void onCancel(Object o) {
        eventSink = null;
    }

    /**
     * Stops rendering {@link #videoTrack} and releases the associated acquired
     * resources (if rendering is in progress).
     */
    private void removeRendererFromVideoTrack() {
        if (videoTrack == null) {
            return;
        }
        try {
            videoTrack.removeSink(surfaceTextureRenderer);
        } catch (IllegalStateException e) {
            Log.w(TAG, "VideoTrack was disposed before its renderer was removed");
        }
    }

    /**
     * Sets the {@code MediaStream} to be rendered by this {@code FlutterRTCVideoRenderer}.
     * The implementation renders the first {@link VideoTrack}, if any, of the
     * specified {@code mediaStream}.
     *
     * @param mediaStream The {@code MediaStream} to be rendered by this
     *                    {@code FlutterRTCVideoRenderer} or {@code null}.
     */
    public void setStream(MediaStream mediaStream, String ownerTag) {
        VideoTrack videoTrack;
        this.mediaStreamId = mediaStream == null ? null : mediaStream.getId();
        this.ownerTag = ownerTag;
        if (mediaStream == null) {
            videoTrack = null;
        } else {
            List<VideoTrack> videoTracks = mediaStream.videoTracks;

            videoTrack = videoTracks.isEmpty() ? null : videoTracks.get(0);
        }

        setVideoTrack(videoTrack);
    }
   /**
     * Sets the {@code MediaStream} to be rendered by this {@code FlutterRTCVideoRenderer}.
     * The implementation renders the first {@link VideoTrack}, if any, of the
     * specified trackId
     *
     * @param mediaStream The {@code MediaStream} to be rendered by this
     *                    {@code FlutterRTCVideoRenderer} or {@code null}.
     * @param trackId The {@code trackId} to be rendered by this
     *                    {@code FlutterRTCVideoRenderer} or {@code null}.
     */
    public void setStream(MediaStream mediaStream,String trackId, String ownerTag) {
        VideoTrack videoTrack;
        this.mediaStreamId = mediaStream == null ? null : mediaStream.getId();
        this.ownerTag = ownerTag;
        if (mediaStream == null) {
            videoTrack = null;
        } else {
            List<VideoTrack> videoTracks = mediaStream.videoTracks;

            videoTrack = videoTracks.isEmpty() ? null : videoTracks.get(0);

            for (VideoTrack track : videoTracks){
                if (track.id().equals(trackId)){
                    videoTrack = track;
                }
            }
        }

        setVideoTrack(videoTrack);
    }

    /**
     * Sets a video track already resolved from its owning PeerConnection.
     *
     * The stream id is retained only for renderer lifecycle bookkeeping. The
     * MediaStream wrapper itself may be replaced or disposed by a Unified Plan
     * renegotiation while the logical stream and track ids remain unchanged.
     */
    public void setTrack(
            VideoTrack videoTrack, String mediaStreamId, String ownerTag) {
        this.mediaStreamId = mediaStreamId;
        this.ownerTag = ownerTag;
        setVideoTrack(videoTrack);
    }

    /**
     * Sets the {@code VideoTrack} to be rendered by this {@code FlutterRTCVideoRenderer}.
     *
     * @param videoTrack The {@code VideoTrack} to be rendered by this
     *                   {@code FlutterRTCVideoRenderer} or {@code null}.
     */
    public void setVideoTrack(VideoTrack videoTrack) {
        VideoTrack oldValue = this.videoTrack;

        if (oldValue != videoTrack || binding != null) {
            binding = null;
            presentation.close();
            if (presentationListener != null) {
                surfaceTextureRenderer.removePresentedFrameListener(presentationListener);
                presentationListener = null;
            }
            if (oldValue != null) {
                removeRendererFromVideoTrack();
            }

            this.videoTrack = videoTrack;
            this.videoTrackId = videoTrack == null ? null : videoTrack.id();

            if (videoTrack != null) {
                try {
                    Log.w(TAG, "FlutterRTCVideoRenderer.setVideoTrack, set video track to " + videoTrack.id());
                    tryAddRendererToVideoTrack(null);
                } catch (Exception e) {
                    Log.e(TAG, "tryAddRendererToVideoTrack " + e);
                }
            } else {
                Log.w(TAG, "FlutterRTCVideoRenderer.setVideoTrack, set video track to null");
            }
        }
    }

    // 同一轨道也允许主动重挂。先隔离上次呈现记录，只有完成 addSink 才返回成功。
    public void bindRemoteVideo(VideoTrack track, String owner, String binding) {
        this.mediaStreamId = null;
        this.ownerTag = owner;
        this.binding = binding;
        this.videoTrack = track;
        try {
            this.videoTrackId = track.id();
            tryAddRendererToVideoTrack(binding);
        } catch (RuntimeException e) {
            setVideoTrack(null);
            throw e;
        }
    }

    private void tryAddRendererToVideoTrack(final String binding) {
        if (videoTrack != null) {
            EglBase.Context sharedContext = EglUtils.getRootEglBaseContext();

            if (sharedContext == null) {
                throw new IllegalStateException("缺少视频渲染上下文");
            }

            surfaceTextureRenderer.release();
            listenRendererEvents(binding);
            surfaceTextureRenderer.init(sharedContext, rendererEvents);
            surfaceTextureRenderer.surfaceCreated(producer);

            // 每个实际 Track 独立拥有门禁；旧渲染回调不能填充新 Track 的呈现记录。
            PresentedFrameGate current = new PresentedFrameGate();
            presentation = current;
            presentationListener = timestamp -> {
                PresentedFrameGate.Receipt receipt = current.presented(timestamp);
                EventChannel.EventSink sink = eventSink;
                if (binding != null && sink != null && current == presentation && current.takeFirstPresentation()) {
                    publishFirstFrame(binding, sink);
                }
                publishPresentation(current, binding, receipt);
            };
            surfaceTextureRenderer.addPresentedFrameListener(presentationListener);
            videoTrack.addSink(surfaceTextureRenderer);
        }
    }

    public boolean checkMediaStream(String id, String ownerTag) {
        if (null == id || null == mediaStreamId || ownerTag == null || !ownerTag.equals(this.ownerTag)) {
            return false;
        }
        return id.equals(mediaStreamId);
    }

    public boolean checkVideoTrack(String id, String ownerTag) {
        if (binding != null || null == id || null == videoTrackId || ownerTag == null || !ownerTag.equals(this.ownerTag)) {
            return false;
        }
        return id.equals(videoTrackId);
    }
}
