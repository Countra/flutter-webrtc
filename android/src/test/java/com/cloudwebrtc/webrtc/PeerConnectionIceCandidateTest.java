package com.cloudwebrtc.webrtc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.cloudwebrtc.webrtc.utils.ConstraintsMap;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.MethodChannel.Result;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Map;
import org.junit.After;
import org.junit.Test;
import org.webrtc.IceCandidate;
import org.webrtc.PeerConnection;

public class PeerConnectionIceCandidateTest {
  private final BinaryMessenger messenger = new BinaryMessenger() {
    @Override public void send(String channel, ByteBuffer message) {}
    @Override public void send(String channel, ByteBuffer message, BinaryReply callback) {}
    @Override public void setMessageHandler(String channel, BinaryMessageHandler handler) {}
  };
  private final MethodCallHandlerImpl handler = new MethodCallHandlerImpl(null, messenger, null);

  // 使用真实方法处理器和候选对象，仅替换需要 JNI 的添加动作。
  private static final class CandidatePeer extends PeerConnection {
    private final boolean accepted;
    private IceCandidate candidate;
    private int calls;

    CandidatePeer(boolean accepted) {
      super(() -> 0L);
      this.accepted = accepted;
    }

    @Override public boolean addIceCandidate(IceCandidate candidate) {
      calls++;
      this.candidate = candidate;
      return accepted;
    }
  }

  private static final class Reply implements Result {
    private int successes;
    private int failures;
    private Object value;
    private String code;
    private String message;

    @Override public void success(Object value) {
      successes++;
      this.value = value;
    }
    @Override public void error(String code, String message, Object details) {
      failures++;
      this.code = code;
      this.message = message;
    }
    @Override public void notImplemented() { throw new AssertionError("未处理的方法调用"); }
  }

  @SuppressWarnings("unchecked")
  private void register(CandidatePeer peer) throws Exception {
    PeerConnectionObserver observer = new PeerConnectionObserver(null, handler, messenger, "peer");
    observer.setPeerConnection(peer);
    // 沿用真实查找路径，不为测试增加生产接口或创建原生 Peer。
    Field field = MethodCallHandlerImpl.class.getDeclaredField("mPeerConnectionObservers");
    field.setAccessible(true);
    ((Map<String, PeerConnectionObserver>) field.get(handler)).put("peer", observer);
  }

  private ConstraintsMap candidate() {
    ConstraintsMap value = new ConstraintsMap();
    value.putString("candidate", "candidate:1 1 udp 100 192.0.2.1 4000 typ host");
    value.putString("sdpMid", "video");
    value.putInt("sdpMLineIndex", 0);
    return value;
  }

  @After public void cleanup() { handler.executor.shutdownNow(); }

  @Test public void rejectedCandidateRepliesWithOneError() throws Exception {
    CandidatePeer peer = new CandidatePeer(false);
    register(peer);
    Reply reply = new Reply();
    handler.peerConnectionAddICECandidate(candidate(), "peer", reply);
    assertEquals(1, peer.calls);
    assertEquals(0, reply.successes);
    assertEquals(1, reply.failures);
    assertEquals("peerConnectionAddICECandidate", reply.code);
    assertEquals("peerConnectionAddICECandidate(): candidate rejected", reply.message);
  }

  @Test public void missingPeerRepliesOnceWithoutSuccess() {
    Reply reply = new Reply();
    handler.peerConnectionAddICECandidate(candidate(), "missing", reply);
    assertEquals(0, reply.successes);
    assertEquals(1, reply.failures);
    assertEquals("peerConnectionAddICECandidate", reply.code);
    assertEquals("peerConnectionAddICECandidate(): peerConnection is null", reply.message);
  }

  @Test public void acceptedCandidatePreservesMediaZeroAndRepliesOnce() throws Exception {
    CandidatePeer peer = new CandidatePeer(true);
    register(peer);
    Reply reply = new Reply();
    handler.peerConnectionAddICECandidate(candidate(), "peer", reply);
    assertEquals(1, peer.calls);
    assertEquals("video", peer.candidate.sdpMid);
    assertEquals(0, peer.candidate.sdpMLineIndex);
    assertEquals(candidate().getString("candidate"), peer.candidate.sdp);
    assertEquals(1, reply.successes);
    assertEquals(0, reply.failures);
    assertNull(reply.value);
  }
}
