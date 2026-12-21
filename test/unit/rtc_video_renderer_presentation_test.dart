import 'dart:async';

import 'package:flutter/services.dart';

import 'package:flutter_test/flutter_test.dart';

import 'package:flutter_webrtc/src/native/media_stream_track_impl.dart';
import 'package:flutter_webrtc/src/native/rtc_rtp_receiver_impl.dart';
import 'package:flutter_webrtc/src/native/rtc_video_renderer_impl.dart';
import 'package:webrtc_interface/webrtc_interface.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('FlutterWebRTC.Method');
  const events = MethodChannel('FlutterWebRTC/Texture11');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late RTCVideoRenderer renderer;
  late List<(String, int)> presented;
  late List<MethodCall> calls;

  setUp(() async {
    calls = [];
    presented = [];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'createVideoRenderer') return {'textureId': 11};
      if (call.method == 'videoRendererBindRemoteVideo') return true;
      return null;
    });
    messenger.setMockMethodCallHandler(events, (_) async => null);
    renderer = RTCVideoRenderer();
    renderer.onFramePresented = (revision, timestamp) {
      presented.add((revision, timestamp));
    };
    await renderer.initialize();
  });

  tearDown(() async {
    await renderer.dispose();
    messenger.setMockMethodCallHandler(channel, null);
    messenger.setMockMethodCallHandler(events, null);
  });

  void frame(String revision, int timestamp, {String? binding}) {
    renderer.eventListener({
      'event': 'didFramePresented',
      if (binding != null) 'binding': binding,
      'revision': revision,
      'rtpTimestamp': '$timestamp',
    });
  }

  RTCTrackEvent video(
      {String peer = 'current', String id = '0', String? sourcePeer}) {
    final track = MediaStreamTrackNative('0', '', 'video', true, 'current');
    final source =
        MediaStreamTrackNative(id, '', 'video', true, sourcePeer ?? peer);
    return RTCTrackEvent(
      receiver:
          RTCRtpReceiverNative('receiver', source, RTCRtpParameters(), peer),
      track: track,
      streams: [],
    );
  }

  test('无流视频使用接收器精确挂载，同轨重挂隔离旧回调', () async {
    await renderer.bindRemoteVideo(video());
    expect(calls.last.arguments, {
      'peerConnectionId': 'current',
      'receiverId': 'receiver',
      'trackId': '0',
      'binding': '1',
      'textureId': 11,
    });
    expect(renderer.renderVideo, isTrue);
    await renderer.armPresentation('a', 0);
    await renderer.bindRemoteVideo(video());
    await renderer.armPresentation('a', 0);
    expect(calls.last.arguments['binding'], '2');
    frame('a', 0, binding: '1');
    frame('a', 0);
    renderer.eventListener({
      'event': 'didTextureChangeVideoSize',
      'width': 100,
      'height': 100,
      'binding': '1'
    });
    expect(renderer.videoWidth, 0);
    expect(presented, isEmpty);
    frame('a', 0, binding: '2');
    expect(presented, [('a', 0)]);
    await renderer.setSrcObject();
    expect(renderer.renderVideo, isFalse);
  });

  test('不同连接或错误轨道不能通过同名回退挂载', () async {
    for (final event in [
      video(peer: 'other'),
      video(sourcePeer: 'other'),
      video(id: 'another')
    ]) {
      await expectLater(
          renderer.bindRemoteVideo(event),
          throwsA(isA<PlatformException>()
              .having((e) => e.code, 'code', 'desktop_invalid_track')));
    }
    expect(
        calls.any((c) => c.method == 'videoRendererBindRemoteVideo'), isFalse);
  });

  test('旧挂载的预约迟到失败不能撤销新挂载的同名预约', () async {
    final old = Completer<void>();
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'videoRendererBindRemoteVideo') return true;
      if (call.method == 'videoRendererArmPresentation' &&
          call.arguments['binding'] == '1') {
        await old.future;
        throw PlatformException(code: 'old');
      }
      return null;
    });
    await renderer.bindRemoteVideo(video());
    final failed = expectLater(
        renderer.armPresentation('a', 0), throwsA(isA<PlatformException>()));
    await renderer.bindRemoteVideo(video());
    await renderer.armPresentation('a', 0);
    old.complete();
    await failed;
    frame('a', 1, binding: '2');
    expect(presented, [('a', 1)]);
  });

  test('原生未确认挂载不能将呈现器标为就绪', () async {
    messenger.setMockMethodCallHandler(channel, (_) async => null);
    await expectLater(
        renderer.bindRemoteVideo(video()), throwsA(isA<PlatformException>()));
    expect(renderer.renderVideo, isFalse);
  });

  test('只接受当前边界的真实 RTP 回执，首次渲染事件不代替确认', () async {
    await renderer.armPresentation('first', 100);
    final request = calls.last;
    expect(request.method, 'videoRendererArmPresentation');
    expect(request.arguments, {
      'textureId': 11,
      'revision': 'first',
      'rtpTimestamp': '100',
    });
    renderer.eventListener({'event': 'didFirstFrameRendered'});
    frame('first', 99);
    await renderer.armPresentation('second', 102);
    frame('first', 102);
    expect(presented, isEmpty);
    frame('second', 102);
    frame('second', 103);
    expect(presented, [('second', 102)]);
  });

  test('零值与 RTP 回绕有效，旧周期回执不能确认新内容', () async {
    await renderer.armPresentation('wrap', 0);
    frame('wrap', 0xffffffff);
    expect(presented, isEmpty);
    frame('wrap', 0);
    expect(presented, [('wrap', 0)]);
  });

  test('解绑来源后迟到回执失效', () async {
    await renderer.armPresentation('source', 5);
    await renderer.setSrcObject(stream: null);
    frame('source', 5);
    expect(presented, isEmpty);
  });

  test('销毁后回执与新登记均不得生效', () async {
    await renderer.armPresentation('closed', 8);
    await renderer.dispose();
    frame('closed', 8);
    expect(presented, isEmpty);
    await expectLater(renderer.armPresentation('new', 9), throwsStateError);
  });

  test('登记失败清除该次等待，不能接收迟到成功回执', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'videoRendererArmPresentation') {
        throw PlatformException(code: 'invalid_boundary');
      }
      return null;
    });
    await expectLater(renderer.armPresentation('failed', 20),
        throwsA(isA<PlatformException>()));
    frame('failed', 20);
    expect(presented, isEmpty);
  });
}
