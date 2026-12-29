# Third-party notices

## NetherNetProxy (MIT)

`app/src/main/java/za/co/dumbdumbdatacenter/blockbridge/protocol/Templates.kt` contains server packet payloads
recorded by NetherNetProxy, and `HandoffHandshake` in `protocol/Bedrock.kt` follows its
`serveTransfer` sequence. Source: https://github.com/FlowLabsWorks/NetherNetProxy

```
MIT License

Copyright (c) 2026 FlowLabsWorks

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## go-nethernet (MIT, Copyright (c) 2019 Dragonfly Tech)

The discovery codec, ServerData layout and signal parsing were written to match
https://github.com/df-mc/go-nethernet. The unit tests reuse its ServerData byte vectors and
signal parsing cases.

## Libraries shipped in the APK

- **stream-webrtc-android** (Apache-2.0), Stream's Android build of Google's libwebrtc
  (BSD-3-Clause). https://github.com/GetStream/webrtc-android
- **AndroidX** Core, Activity, Lifecycle and Compose (Apache-2.0).
- **Kotlin standard library** and **kotlinx.coroutines** (Apache-2.0).
