"""Force-cast the Hub Display page to the Office Display Nest Hub (DashCast). Run with /usr/bin/python3.
Procedure from skill nest-hub-dashboard-casting: quit_app, wait, start_app, wait, send url. Explicit tap only."""
import os
import sys
import time

HUB_DIR = os.path.expanduser("~/Projects/Apps/Hub Display")
sys.path.insert(0, HUB_DIR)
import keepalive  # noqa: E402  (lan_ip, APP, NS)

NAME, PORT = "Office Display", 8799


def main():
    import pychromecast
    from pychromecast.controllers import BaseController
    cs, browser = pychromecast.get_listed_chromecasts(friendly_names=[NAME], timeout=15)
    try:
        if not cs:
            print("hub not found"); return 2
        c = cs[0]; c.wait(timeout=10)

        class D(BaseController):
            def __init__(s): super().__init__(keepalive.NS, keepalive.APP)
        d = D(); c.register_handler(d)
        if c.app_id:
            c.quit_app(); time.sleep(4)
        c.start_app(keepalive.APP); time.sleep(4)
        d.send_message({"url": "http://%s:%d/?v=%d" % (keepalive.lan_ip(), PORT, time.time()),
                        "force": True, "reload": True, "reload_time": 0})
        print("cast sent")
        return 0
    finally:
        try:
            for c in cs: c.disconnect(timeout=3)
        except Exception:
            pass
        browser.stop_discovery()


if __name__ == "__main__":
    rc = main()
    sys.stdout.flush()
    os._exit(rc)
