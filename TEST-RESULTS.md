# SoundFi test results

## Public page reader

Tested SoundFi 1.3 on the OnePlus and Windows acoustic link. The phone opened both destinations through the same public page reader.

| Test | Acoustic reply | Round trip |
| --- | --- | --- |
| Example.org through a public redirect, using a two-packet request | 132 B across two packets | 15.92 s |
| IANA's Example Domains guide | 443 B across six packets | 25.05 s |
| CERN's page over plain HTTP | 172 B across two packets | 11.03 s |
| Web search for “OnePlus Nord CE 3” | 115 B across two packets | 9.40 s |

The Windows client had Python socket calls blocked during the Example.org test. PCM loopback also passed with multi-packet requests and replies.

## Search input and HTML preview

Tested SoundFi 1.2 on the OnePlus and Windows acoustic link. A pasted browser search link was converted to the query “NASA Apollo 11”. The phone searched the web and the laptop displayed two NASA results in 5.64 seconds. Opening the Sheldon Brown HTML sample returned a 153-byte text preview in 12.69 seconds.

## Faster text browsing and search

Tested on 14 December 2026 local time with SoundFi 1.1, the OnePlus router, and the Windows client. The software PCM loopback passed at both speeds.

| Test | Acoustic reply | Measured rate | Round trip |
| --- | --- | --- | --- |
| Hello World, Audible Fastest | 12 B | 11.2 B/s | 4.06 s |
| PhoneCel, Audible Fastest | 83 B | 26.3 B/s | 7.38 s |
| PhoneCel, slower audio mode | 83 B | 13.8 B/s | 11.15 s |
| Search for “OnePlus Nord CE 3”, Audible Fastest | 115 B across two packets | 20.7 B/s | 9.28 s |

The router fetched 363 bytes from the PhoneCel site and sent its 82 bytes of visible text plus a one-byte format marker. It fetched a 5,336-byte search feed and returned two titles and domains. The Windows client ran the search with Python socket calls blocked.

## Original router and Windows demo

Tested on 14 December 2026 local time with the OnePlus Nord CE 3 running the Android router and a Windows laptop running the client. Both used their built-in speakers and microphones.

| Test | Result | Acoustic reply | Measured rate | Round trip |
| --- | --- | --- | --- | --- |
| Software PCM loopback | Passed Hello World, URL, two response packets, CRC rejection, and gzip rendering | | | |
| Hello World | The router decoded the message and the laptop decoded the reply | 12 B | 6.5 B/s | 5.54 s |
| Live UUID page | HTTP 200 on the router and a fresh ID displayed on Windows | 67 B | 13.1 B/s | 10.63 s |
| Repeat with Python sockets blocked in the client | A different live ID displayed on Windows | 67 B | 13.1 B/s | 10.28 s |
| Example Domain HTML | HTTP 200 on the router, all five packets reassembled and rendered as text on Windows | 401 B | 12.6 B/s | 36.28 s |

The live page requests returned 53 HTTP body bytes each. The acoustic payload included the request ID and HTTP Date header. The first request returned `9980f49b-a446-4166-a6bb-ac7561379f10` and the repeat returned `d73d9a87-c5a7-4afd-bb52-f233069bc080`.

The phone received the first Hello World attempt, but Windows timed out on the reply. The successful tests used the phone's media volume at 15/30 and the laptop's default built-in audio devices. Windows remained online during the socket-blocked run. The hardware tests used the laptop client.
