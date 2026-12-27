"""Bounded downloads of already-reviewed official text/metadata only."""
import http.client
import random
import socket
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

TRANSIENT_HTTP={429,502,503,504}

def request_bytes(url,limit,*,attempts=7,timeout=30):
    """Read at most limit bytes. Caller independently verifies exact Git identity."""
    if not 1 <= attempts <= 7 or limit <= 0:
        raise ValueError("invalid bounded request")
    for i in range(attempts):
        retry_after=0.0
        try:
            with urlopen(url,timeout=timeout) as response:
                return response.read(limit)
        except HTTPError as err:
            if err.code not in TRANSIENT_HTTP or i+1==attempts:
                raise
            try: retry_after=max(0.0,float(err.headers.get("Retry-After","0")))
            except (ValueError,TypeError): pass
            reason=f"HTTP {err.code}"
            err.close()
        except (URLError,TimeoutError,socket.timeout,http.client.IncompleteRead,ConnectionError) as err:
            if i+1==attempts: raise
            reason=type(err).__name__
        # No retry on identity/size/hash errors: those are caller failures, never HTTP retry.
        delay=min(30.0,max(retry_after,2**i)+random.random())
        print(f"Transient {reason}; retry {i+2}/{attempts} in {delay:.1f}s",file=sys.stderr,flush=True)
        time.sleep(delay)
    raise RuntimeError("bounded request exhausted")
