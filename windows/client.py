"""SoundFi's Windows speaker and microphone client."""

import argparse
from concurrent.futures import CancelledError
from contextlib import ExitStack
import ctypes
import gzip
from html.parser import HTMLParser
import io
from pathlib import Path
import queue
import secrets
import struct
import threading
import time
from urllib.parse import parse_qs, urlsplit, urlunsplit
import zlib

DEMO = "https://httpbingo.org/uuid"
EXAMPLE = "https://example.com/"
PHONECEL = "https://phone.imnowhereinthe.space/"
HTML_SAMPLE = "https://www.sheldonbrown.com/web_sample1.html"
RATE = 48000
FRAME = 1024
HELLO, REQUEST, REPLY, SEARCH = 1, 2, 3, 4
PART_BYTES, OVERHEAD, MAX_PARTS = 87, 9, 13
MAX_MESSAGE = PART_BYTES * MAX_PARTS
MAX_QUERY = 256
MAX_PAGE_TEXT = 4096


class Modem:
    def __enter__(self):
        path = Path(__file__).parent / "build" / "soundfi.dll"
        self.dll = ctypes.CDLL(str(path))
        pointer, integer = ctypes.c_void_p, ctypes.c_int
        byte_string = ctypes.c_char_p
        methods = (
            ("open", [], pointer),
            ("close", [pointer], None),
            ("encode", [pointer, byte_string, integer, ctypes.c_bool, ctypes.POINTER(integer)], pointer),
            ("decode", [pointer, byte_string, integer, pointer], integer),
            ("receiving", [pointer], ctypes.c_bool),
        )
        for name, arguments, result in methods:
            function = getattr(self.dll, f"soundfi_{name}")
            function.argtypes = arguments
            function.restype = result
        self.handle = self.dll.soundfi_open()
        self.buffer = ctypes.create_string_buffer(96)
        return self

    def __exit__(self, *_):
        self.dll.soundfi_close(self.handle)

    def encode(self, packet, fastest=True):
        samples = ctypes.c_int()
        waveform = self.dll.soundfi_encode(self.handle, packet, len(packet), fastest, ctypes.byref(samples))
        if not waveform:
            raise RuntimeError("Waveform encoding failed.")
        return ctypes.string_at(waveform, samples.value * 2)

    def decode(self, pcm):
        size = self.dll.soundfi_decode(self.handle, pcm, len(pcm), self.buffer)
        return self.buffer.raw[:size]

    def receiving(self):
        return self.dll.soundfi_receiving(self.handle)


def make_packet(kind, request_id, index, total, body):
    frame = struct.pack(">BHBB", kind, request_id, index, total) + body
    return frame + struct.pack(">I", zlib.crc32(frame))


def make_packets(kind, request_id, body):
    parts = [body[index:index + PART_BYTES] for index in range(0, len(body), PART_BYTES)]
    return [make_packet(kind, request_id, index, len(parts), part) for index, part in enumerate(parts)]


def parse_packet(frame):
    if not OVERHEAD < len(frame) <= PART_BYTES + OVERHEAD:
        return None
    kind, request_id, index, total = struct.unpack(">BHBB", frame[:5])
    if not (HELLO <= kind <= SEARCH and 0 <= index < total <= MAX_PARTS):
        return None
    if struct.unpack(">I", frame[-4:])[0] != zlib.crc32(frame[:-4]):
        return None
    return kind, request_id, index, total, frame[5:-4]


class VisibleText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.hidden = 0

    def handle_starttag(self, tag, _attrs):
        if tag in ("head", "style", "script"):
            self.hidden += 1

    def handle_endtag(self, tag):
        if tag in ("head", "style", "script") and self.hidden:
            self.hidden -= 1

    def handle_data(self, text):
        if not self.hidden and text.strip():
            self.parts.append(text.strip())


def render(answer):
    flags, data = answer[0], answer[1:]
    if flags & 0x80:
        with gzip.GzipFile(fileobj=io.BytesIO(data)) as stream:
            data = stream.read(MAX_PAGE_TEXT + 1)
        if len(data) > MAX_PAGE_TEXT:
            raise ValueError("Decoded page exceeds the demo size limit.")
    kind = flags & 127
    content = data.decode("utf-8", errors="replace")
    if kind == 1:
        date, request_id = content.split("\n", 1)
        return (
            "Connected through SoundFi\n\n"
            "The router fetched this request ID from the internet.\n\n"
            f"Server time\n{date}\n\nRequest ID\n{request_id}"
        )
    if kind == 2:
        parser = VisibleText()
        parser.feed(content)
        return "\n\n".join(parser.parts)
    if kind == 0:
        return f"Request failed\n\n{content}"
    if kind == 5:
        return f"Web search\n\n{content}"
    return content


def page_address(text):
    if not text or any(char.isspace() for char in text):
        return None
    explicit = "://" in text
    try:
        address = urlsplit(text if explicit else f"https://{text}")
        host = address.hostname
        if address.username is not None or address.password is not None:
            return None
    except ValueError:
        return None
    if address.scheme not in ("http", "https") or not host:
        return None
    if not explicit and "." not in host and ":" not in host:
        return None
    return urlunsplit(address._replace(path=address.path or "/", fragment=""))


def search_query(text):
    try:
        address = urlsplit(text)
        search_path = address.path.rstrip("/").endswith("/search")
        duckduckgo_home = address.hostname in ("duckduckgo.com", "www.duckduckgo.com") and address.path in ("", "/")
        if address.scheme in ("http", "https") and (search_path or duckduckgo_home):
            query = parse_qs(address.query)
            for parameter in ("q", "p"):
                if parameter in query:
                    return query[parameter][0].strip()
    except ValueError:
        pass
    return text


def request_for(text, kind=None):
    if kind == HELLO:
        return HELLO, "Hello World"
    if "://" in text and "@" in text:
        try:
            address = urlsplit(text)
        except ValueError:
            address = None
        if address and (address.username is not None or address.password is not None):
            raise ValueError("Use an address without login credentials.")
    query = search_query(text)
    if kind == SEARCH or (kind is None and query != text):
        return SEARCH, query
    address = page_address(text)
    if kind == REQUEST:
        if not text:
            return REQUEST, PHONECEL
        if address is None:
            raise ValueError("Enter a public HTTP or HTTPS address.")
    if address is not None:
        return REQUEST, address
    return SEARCH, query


def open_speaker(device):
    import sounddevice

    return sounddevice.RawOutputStream(
        samplerate=RATE, channels=1, dtype="int16", device=device, latency="low"
    )


def transfer(request, kind, input_device, output_device, timeout, report, fastest=True, *,
             cancel=None, speaker=None):
    import sounddevice

    cancel = cancel if cancel is not None else threading.Event()

    def check_cancelled():
        if cancel.is_set():
            raise CancelledError

    def write_pcm(stream, pcm):
        for offset in range(0, len(pcm), FRAME * 2):
            check_cancelled()
            stream.write(pcm[offset:offset + FRAME * 2])

    check_cancelled()
    body = request.encode()
    limit = MAX_QUERY if kind == SEARCH else MAX_MESSAGE
    if not 0 < len(body) <= limit:
        raise ValueError(f"Enter a search or web address using up to {limit} UTF-8 bytes.")
    request_id = secrets.randbelow(65536)
    packets = make_packets(kind, request_id, body)
    started = time.monotonic()
    report(f"Sending {request} through the speaker")
    with ExitStack() as resources, Modem() as encoder:
        if speaker is None:
            speaker = open_speaker(output_device)
            resources.callback(speaker.close, ignore_errors=True)
        check_cancelled()
        speaker.start()
        try:
            for index, packet in enumerate(packets):
                check_cancelled()
                if index:
                    write_pcm(speaker, bytes(RATE // 5 * 2))
                write_pcm(speaker, encoder.encode(packet, fastest))
            check_cancelled()
        except BaseException:
            speaker.abort(ignore_errors=True)
            raise
        speaker.stop()

    check_cancelled()
    listening = time.monotonic()
    deadline = listening + timeout
    mark = None
    first = None
    parts = {}
    expected = None
    audio_frames = queue.Queue(maxsize=64)

    def capture(buffer, _frames, _time_info, _status):
        try:
            audio_frames.put_nowait(bytes(buffer))
        except queue.Full:
            pass

    report("Listening for acoustic reply")
    with Modem() as decoder, sounddevice.RawInputStream(
        samplerate=RATE, blocksize=FRAME, channels=1, dtype="int16", device=input_device,
        callback=capture
    ):
        while True:
            check_cancelled()
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            try:
                buffer = audio_frames.get(timeout=min(0.05, remaining))
            except queue.Empty:
                continue
            check_cancelled()
            now = time.monotonic()
            frame = parse_packet(decoder.decode(buffer))
            receiving = decoder.receiving()
            if receiving and mark is None:
                mark = now
            if frame is not None:
                kind, nonce, index, total, body = frame
                if kind == REPLY and nonce == request_id and (expected is None or expected == total):
                    expected = total
                    if first is None:
                        first = mark or listening
                    parts[index] = body
                    count = sum(len(part) for part in parts.values())
                    report(f"{count} acoustic bytes received · {len(parts)}/{total} packets")
                    if len(parts) == total:
                        seconds = max(now - first, 0.001)
                        report(f"{count / seconds:.1f} B/s over {seconds:.2f} s · {now - started:.2f} s round trip")
                        return render(b"".join(parts[i] for i in range(total)))
            if not receiving:
                mark = None
    raise TimeoutError(f"No complete acoustic reply ({len(parts)} packets). Check that the router is listening.")


def self_test():
    expected = [
        make_packet(HELLO, 123, 0, 1, b"Hello World"),
        make_packet(REQUEST, 456, 0, 1, DEMO.encode()),
        make_packet(REPLY, 456, 0, 2, bytes(range(PART_BYTES))),
        make_packet(REPLY, 456, 1, 2, b"last packet"),
        make_packet(SEARCH, 567, 0, 1, b"NASA Apollo 11"),
        *make_packets(REQUEST, 678, b"https://example.com/?query=" + b"a" * 100),
    ]
    silence = bytes(FRAME * 8)
    with Modem() as encoder, Modem() as decoder:
        received = []
        for index, packet in enumerate(expected):
            pcm = silence + encoder.encode(packet, fastest=index % 2 == 0) + silence
            for offset in range(0, len(pcm), FRAME * 2):
                message = decoder.decode(pcm[offset:offset + FRAME * 2])
                if message:
                    assert parse_packet(message) is not None
                    received.append(message)
        assert received == expected, (received, expected)
        assert parse_packet(expected[0][:-1] + bytes([expected[0][-1] ^ 1])) is None
        assert render(bytes([0x83]) + gzip.compress(b"reconstructed page")) == "reconstructed page"
    assert request_for("NASA Apollo 11") == (SEARCH, "NASA Apollo 11")
    assert request_for("https://www.google.com/search?q=moon+landing&sourceid=chrome") == (SEARCH, "moon landing")
    assert request_for("https://www.britannica.com/topic/Moon-landing") == (
        REQUEST, "https://www.britannica.com/topic/Moon-landing"
    )
    assert request_for("example.org/?p=10") == (REQUEST, "https://example.org/?p=10")
    assert request_for("http://example.org/") == (REQUEST, "http://example.org/")
    assert request_for(HTML_SAMPLE) == (REQUEST, HTML_SAMPLE)
    assert request_for(HTML_SAMPLE, SEARCH) == (SEARCH, HTML_SAMPLE)
    print("PCM loopback passed at both speeds: Hello World, URL, search, multi-packet requests and replies, CRC rejection, gzip rendering.")
    print("Input routing passed: keywords, pasted search and page links, and explicit page opening.")


def gui(args):
    import tkinter as tk
    from tkinter import ttk

    root = tk.Tk()
    root.title("SoundFi")
    root.geometry("620x500")
    panel = ttk.Frame(root, padding=20)
    panel.pack(fill="both", expand=True)
    ttk.Label(panel, text="SoundFi", font=("Segoe UI", 24, "bold")).pack(anchor="w")
    ttk.Label(panel, text="Laptop client").pack(anchor="w", pady=(3, 12))
    ttk.Label(panel, text="Web address or search").pack(anchor="w")
    address = tk.StringVar(value=args.url)
    entry = ttk.Entry(panel, textvariable=address)
    entry.pack(fill="x")
    buttons = ttk.Frame(panel)
    buttons.pack(fill="x", pady=12)
    state = tk.StringVar(value="Preparing speakers")
    slow = tk.BooleanVar(value=args.reliable)
    events = queue.SimpleQueue()
    requests = queue.SimpleQueue()
    active_cancel = None
    ttk.Label(panel, textvariable=state, wraplength=565).pack(anchor="w")
    reading = ttk.Frame(panel)
    reading.pack(fill="both", expand=True, pady=(12, 0))
    scrollbar = ttk.Scrollbar(reading)
    scrollbar.pack(side="right", fill="y")
    page = tk.Text(reading, wrap="word", font=("Segoe UI", 12), padx=20, pady=20,
                   yscrollcommand=scrollbar.set,
                   bg="#101010", fg="#f8f8f8", relief="flat", state="disabled")
    page.pack(side="left", fill="both", expand=True)
    scrollbar.configure(command=page.yview)
    page.tag_config("heading", font=("Segoe UI", 17, "bold"), spacing3=6)

    def display(text):
        page.configure(state="normal")
        page.delete("1.0", "end")
        page.insert("1.0", text)
        if "\n" in text:
            page.tag_add("heading", "1.0", "1.end")
        page.configure(state="disabled")

    def start(kind=None):
        nonlocal active_cancel
        if search.instate(["disabled"]):
            return
        display("")
        try:
            kind, request = request_for(address.get().strip(), kind)
        except ValueError as error:
            state.set(str(error))
            return
        for button in (search, fetch, hello, mode):
            button.state(["disabled"])
        stop_button.state(["!disabled"])
        state.set("Starting transfer")
        fastest = not slow.get()
        cancel = threading.Event()
        active_cancel = cancel
        requests.put((request, kind, fastest, cancel))

    def audio_worker():
        try:
            import sounddevice
        except Exception as error:
            events.put(("audio_unavailable", str(error)))
            return
        speaker = None
        try:
            try:
                speaker = open_speaker(args.output)
            except Exception as error:
                events.put(("speaker_error", str(error)))
            else:
                events.put(("speaker_ready", ""))
            for request, kind, fastest, cancel in iter(requests.get, None):
                try:
                    if cancel.is_set():
                        raise CancelledError
                    if speaker is None:
                        events.put(("status", "Opening speakers"))
                        speaker = open_speaker(args.output)
                    result = transfer(request, kind, args.input, args.output, args.timeout,
                                      lambda value: events.put(("status", value)), fastest,
                                      cancel=cancel, speaker=speaker)
                    events.put(("page", result))
                except CancelledError:
                    events.put(("stopped", ""))
                except TimeoutError as error:
                    events.put(("timeout", str(error)))
                except Exception as error:
                    if speaker is not None and isinstance(error, sounddevice.PortAudioError):
                        speaker.close(ignore_errors=True)
                        speaker = None
                    events.put(("error", str(error)))
        finally:
            if speaker is not None:
                speaker.close(ignore_errors=True)

    def stop():
        if active_cancel is not None:
            active_cancel.set()
            stop_button.state(["disabled"])
            state.set("Stopping transfer")

    def poll():
        nonlocal active_cancel
        while not events.empty():
            kind, value = events.get()
            if kind == "audio_unavailable":
                state.set("Audio unavailable")
                display(value)
                continue
            if kind in ("speaker_ready", "speaker_error"):
                state.set("Ready" if kind == "speaker_ready" else f"Could not open speakers. {value}")
                for button in (search, fetch, hello, mode):
                    button.state(["!disabled"])
                continue
            if kind == "status":
                if not active_cancel.is_set():
                    state.set(value)
                continue
            if active_cancel.is_set() or kind == "stopped":
                state.set("Transfer stopped. Ready to try again.")
            elif kind == "timeout":
                state.set(value)
            elif kind == "error":
                state.set("Transfer failed")
                display(value)
            else:
                display(value)
            active_cancel = None
            stop_button.state(["disabled"])
            for button in (search, fetch, hello, mode):
                button.state(["!disabled"])
        root.after(60, poll)

    def close():
        stop()
        requests.put(None)
        root.destroy()

    search = ttk.Button(buttons, text="Search web", command=lambda: start(SEARCH))
    search.pack(side="left")
    fetch = ttk.Button(buttons, text="Open page", command=lambda: start(REQUEST))
    fetch.pack(side="left", padx=(8, 0))
    hello = ttk.Button(buttons, text="Test Hello World", command=lambda: start(HELLO))
    hello.pack(side="left", padx=8)
    stop_button = ttk.Button(buttons, text="Stop", command=stop)
    stop_button.pack(side="left", padx=(0, 8))
    stop_button.state(["disabled"])
    mode = ttk.Checkbutton(buttons, text="Slower audio mode", variable=slow)
    mode.pack(side="left")
    for button in (search, fetch, hello, mode):
        button.state(["disabled"])
    entry.bind("<Return>", lambda _event: start())
    root.bind("<Escape>", lambda _event: stop())
    root.protocol("WM_DELETE_WINDOW", close)
    entry.focus_set()
    entry.selection_range(0, "end")
    poll()
    threading.Thread(target=audio_worker, daemon=True).start()
    root.mainloop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--hello", action="store_true")
    group.add_argument("--fetch", action="store_true")
    group.add_argument("--search", metavar="QUERY")
    group.add_argument("--self-test", action="store_true")
    parser.add_argument("--url", default=PHONECEL)
    parser.add_argument("--reliable", action="store_true")
    parser.add_argument("--input", type=int)
    parser.add_argument("--output", type=int)
    parser.add_argument("--timeout", type=float, default=120)
    args = parser.parse_args()
    if args.self_test:
        self_test()
    elif args.hello or args.fetch or args.search is not None:
        try:
            if args.hello:
                kind, request = request_for("", HELLO)
            elif args.search is not None:
                kind, request = request_for(args.search.strip(), SEARCH)
            else:
                kind, request = request_for(args.url, REQUEST)
            print(transfer(request, kind, args.input, args.output, args.timeout,
                           lambda line: print(line, flush=True), fastest=not args.reliable))
        except Exception as error:
            parser.exit(1, f"{error}\n")
    else:
        gui(args)


if __name__ == "__main__":
    main()
