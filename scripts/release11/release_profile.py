# SPDX-License-Identifier: GPL-3.0-only
"""Explicit, fail-closed release profile. Historical 1.1.0 controls retain default."""
import os
PROFILES={
 "1.1.0":(2,"1.0.0",1,599179668,"ae9e7dff4e08a99864d3c21420b242930fdd1e41fa1b65aed1962db009950edb"),
 "1.1.1":(3,"1.1.0",2,27945645,"3e45c5541b81b5e400917d938e679ee00aafd07fa1081e76188c0949bc531516"),
 "1.1.2":(4,"1.1.1",3,28068525,"21415d40f38b099445779cd943f99de5313281c6f792fc909fe742b91b4e33a8"),
 "1.2.0":(5,"1.1.2",4,29096733,"c1f2ac677478db82ccb67056c1e66623ea623f494c7dbebd747c3e2bc715f635"),
}
VERSION=os.environ.get("DARKLINE_RELEASE_PROFILE","1.1.0")
if VERSION not in PROFILES:raise ValueError("unreviewed release profile")
VERSION_CODE,OLD_VERSION,OLD_VERSION_CODE,OLD_SIZE,OLD_SHA=PROFILES[VERSION]
PACKAGE="com.darkline.phone"
CERT="4efe1b4a1265d792664bbd7309352b8ed590c1bca12cf08cc5a59e39c687d415"
CANDIDATE_ARCHIVE=f"DarkLine-Phone-{VERSION}-corresponding-source-CANDIDATE.tar.gz"
PUBLIC_ARCHIVE=f"DarkLine-Phone-{VERSION}-corresponding-source.tar.gz"
def require_patch():
    if (VERSION,VERSION_CODE) not in {("1.1.1",3),("1.1.2",4),("1.2.0",5)}:raise ValueError("explicit reviewed patch profile required")

LEGAL_REVISION = {"1.1.0":0,"1.1.1":1,"1.1.2":2,"1.2.0":3}[VERSION]
