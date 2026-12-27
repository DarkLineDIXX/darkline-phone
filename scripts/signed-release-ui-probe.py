#!/usr/bin/env python3
"""Parse disposable signed-release UI hierarchy; never read personal device data."""
import argparse,re,xml.etree.ElementTree as ET
PKG="com.darkline.phone"
B=re.compile(r"^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$")
def require(b,msg):
    if not b:raise ValueError(msg)
def box(node):
    m=B.fullmatch(node.get("bounds",""));require(m,"missing UI bounds")
    x1,y1,x2,y2=map(int,m.groups());require(x1<x2 and y1<y2,"empty UI bounds")
    return x1,y1,x2,y2
def center(node):
    x,y,r,b=box(node);return (x+r)//2,(y+b)//2
def labels(node):
    return set(node.get("text","").splitlines())|set(node.get("content-desc","").splitlines())
def find(root,expected):
    rows=[n for n in root.iter("node") if n.get("package")==PKG and labels(n)&set(expected) and n.get("enabled")=="true"]
    require(len(rows)==1,"expected exactly one app label; found "+str(len(rows)))
    return rows[0]
def clickable(root,expected):
    n=find(root,expected);parents={child:parent for parent in root.iter() for child in parent}
    while n.get("clickable")!="true":
        require(n in parents and parents[n].tag=="node","named UI target not clickable")
        n=parents[n];require(n.get("package")==PKG,"clickable ancestor outside app")
    return center(n)
def setting(root,expected):
    label=find(root,expected);lx,ly,lr,lb=box(label)
    rows=[n for n in root.iter("node") if n.get("package")==PKG and n.get("enabled")=="true" and n.get("checkable")=="true" and n.get("checked") in ("true","false")]
    direct=[n for n in rows if n is label or labels(n)&set(expected)]
    if direct:rows=direct
    else:
        rows=[n for n in rows if (lambda b: b[0]>=lx and ly-4 <= (b[1]+b[3])//2 <= lb+4)(box(n))]
    require(len(rows)==1,"expected one matching accessible setting switch; found "+str(len(rows)))
    x,y=center(rows[0]);return x,y,rows[0].get("checked")
def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=("click","setting","present","hidden"));p.add_argument("xml");p.add_argument("labels",nargs="+");a=p.parse_args()
    root=ET.parse(a.xml).getroot()
    if a.mode=="click":print(*clickable(root,a.labels))
    elif a.mode=="setting":print(*setting(root,a.labels))
    elif a.mode=="present":find(root,a.labels)
    else:
        require(not any(n.get("package")==PKG for n in root.iter("node")),"app UI still visible on keyguard")
        require(not any(any(v in n.get("text","") or v in n.get("content-desc","") for v in a.labels) for n in root.iter("node")),"synthetic dial number exposed")
if __name__=="__main__":main()
