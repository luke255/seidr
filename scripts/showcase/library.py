"""Fills run.py's private Navidrome with the same playlists, stars, plays and Wrapped! every time.

library.py URL OUT.json YEAR   (writes each playlist's id by name)
"""
import json,random,sys,time,urllib.request,urllib.parse
L,OUT,YEAR=sys.argv[1:]
def http(url,data=None,h={},method=None):
    r=urllib.request.Request(url,data=data,headers=h,method=method); return json.loads(urllib.request.urlopen(r,timeout=30).read() or b"{}")
tok=lambda u,p: http(L+"/auth/login",json.dumps({"username":u,"password":p}).encode(),{"Content-Type":"application/json"})["token"]
def nd(t,path,body=None,method=None): return http(L+"/api/"+path,json.dumps(body).encode() if body is not None else None,{"Content-Type":"application/json","X-ND-Authorization":"Bearer "+t},method)
adm=tok("admin","demo")
have={u["userName"] for u in nd(adm,"user")}
for u,n,a in (("demo","Demo",True),("merry","Merry",False),("pippin","Pippin",False)):
    if u not in have: nd(adm,"user",{"userName":u,"name":n,"password":"demo","isAdmin":a},"POST")
def sub(m,u="demo",**k):
    q=[("u",u),("p","demo"),("v","1.16.1"),("c","setup"),("f","json")]
    for a,b in k.items():
        for x in (b if isinstance(b,list) else [b]): q.append((a,x))
    r=http(L+"/rest/"+m+".view",urllib.parse.urlencode(q).encode(),{"Content-Type":"application/x-www-form-urlencoded"})["subsonic-response"]
    assert r["status"]=="ok",(m,r); return r
songs=sub("search3",query="",songCount=500,albumCount=0,artistCount=0)["searchResult3"]["song"]
songs.sort(key=lambda s:(s["album"],s.get("discNumber",1),s["track"],s["title"])) # the scan's order varies
albums=sub("getAlbumList2",type="alphabeticalByName",size=100)["albumList2"]["album"]
by={}
for s in songs: by.setdefault(s["album"],[]).append(s)
for v in by.values(): v.sort(key=lambda s:s["track"])
alb=lambda p: next(v for k,v in by.items() if k.startswith(p))
def song(t): return next(s for s in songs if s["title"].lower().startswith(t.lower()))
rnd=random.Random(42)
def mix(first,n,pool):
    ids=list(dict.fromkeys(song(t)["id"] for t in first)); rest=[s["id"] for p in pool for s in alb(p) if s["id"] not in ids]; rnd.shuffle(rest); return (ids+rest)[:n]
def pick(p,i=0): return alb(p)[i]["title"]
PL={
"Focus Mix":mix([pick("Between"),pick("Clockwork"),pick("Golden Standard"),pick("Point Pleasant")],19,["Between","Clockwork","Golden","Point","Ghosts V:"]),
"Synthwave":mix([pick("Retroconn"),pick("Robot Wars"),pick("Kosmonaut"),pick("8-bit")],24,["Retroconn","Robot Wars","Kosmonaut","8-bit","Sophis","Chromosome","Future"]),
"Roadtrip":mix([pick("Big House"),pick("Red Eyes"),pick("Pushing"),pick("Take to")],36,["Big House","Red Eyes","Pushing","Take to","I Don't"]),
"Chill Mix":mix([pick("Chillhop Essentials - Fall"),pick("netBloc Vol. 42"),pick("Filthy Rhythm, Dirty Soul Mixtape Vol. 3"),pick("Fairytale")],21,["Chillhop Essentials - Fall","Chillhop Essentials - Spring","Chillhop Essentials - Winter","netBloc Vol. 42"]),
"Morning Mix":mix(["On The Run","Building The Machine","NBPD Theme","Hinterlands","Dummy","Daniel","Fixing My Brain","Man Outta Town","Rubituckin"],30,["netBloc","Chillhop Essentials - Winter","Deflone","What I Tell Myself Vol. 2","Filthy"]),
"On Repeat":mix(["Balrog","Building The Machine",pick("Chillhop Essentials - Fall",1),pick("Retroconn",1),pick("netBloc Vol. 42",3),pick("Diplomatic")],40,["Diplomatic","Chrono","Deflone","netBloc","Chillhop"]),
"Rock Favorites":[s["id"] for s in alb("The Butcher")],
}
ex={p["name"]:p["id"] for p in sub("getPlaylists")["playlists"].get("playlist",[])}
for n,ids in PL.items():
    if n in ex: continue
    ex[n]=sub("createPlaylist",name=n,songId=ids)["playlist"]["id"]; time.sleep(1.1)
loved=[s["id"] for s in songs]; rnd.shuffle(loved); want=[alb("Between")[0]["id"],alb("Robot Wars")[0]["id"],song("Balrog")["id"]]
loved=want+[i for i in loved if i not in want]; sub("star",id=loved[:140])
aid=lambda p: next(a["id"] for a in albums if a["name"].startswith(p))
dt=tok("demo","demo")
arts=[a for i in sub("getArtists")["artists"]["index"] for a in i["artist"]]
ar=lambda p: next(a["id"] for a in arts if a["name"].startswith(p))
for k,v in (("albumId",aid("Big House")),("artistId",ar("Brad Sucks")),("albumId",aid("Chillhop Essentials - Spring")),("albumId",aid("netBloc Vol. 42")),("pl",ex["Chill Mix"]),("artistId",ar("Ugress")),("albumId",aid("Between"))):
    if k=="pl": sub("star",id=v)
    else: sub("star",**{k:v})
    time.sleep(1.1)
# Plays, for Anthems, Hot and Rediscover: some lately, some only long ago.
DAY=86400000; now=int(time.time()*1000)
def played(ids,first,last,times):
    for n,i in enumerate(ids):
        t=max(2,times-n//4)
        sub("scrobble",id=[i]*t,time=[now-int(first*DAY-(first-last)*DAY*k/t)-n*60000 for k in range(t)],submission="true")
played([s["id"] for p in ("Chillhop Essentials - Fall","Retroconn","netBloc Vol. 42") for s in alb(p)][:24],70,2,9)
played([s["id"] for p in ("The Butcher","Robot Wars","Take to") for s in alb(p)][:24],500,220,8)
# a made-up year
S=lambda p,i,n:(lambda s:{"id":s["id"],"title":s["title"],"artist":s["artist"],"plays":n})(alb(p)[i])
top=[S("netBloc Vol. 42",4,64),S("Chillhop Essentials - Fall",1,58),S("Retroconn",0,51),S("Between",0,47),S("Robot Wars",0,43)]
AL=lambda p,n:(lambda a:{"id":a["id"],"name":a["name"],"artist":a["artist"],"plays":n})(next(a for a in albums if a["name"].startswith(p)))
w={"wrapped":1,"from":YEAR+"-01-01","to":YEAR+"-11-30","final":True,"minutes":31482,"genres":37,"topSongs":top,
"topArtists":[{"id":ar(n),"name":next(a["name"] for a in arts if a["id"]==ar(n)),"plays":p} for n,p in (("Ugress",312),("Brad Sucks",268),("The Polish",241),("Forget the",197),("Diablo",183))],
"topAlbums":[AL("netBloc Vol. 42",214),AL("Chillhop Essentials - Fall",188),AL("Retroconn",161),AL("Between",149),AL("The Butcher",132)],
"topGenres":[{"name":"Electronic","plays":842},{"name":"Hip-Hop","plays":517},{"name":"Rock","plays":466},{"name":"Chillhop","plays":391},{"name":"New Age","plays":149}],
"months":[2310,2050,2740,2420,2890,3310,3650,3480,2760,2930,2942,0],"topDay":{"date":YEAR+"-07-18","minutes":486}}
n=f"Seidr: Wrapped! {YEAR} (demo)"
if n not in ex:
    ids=[t["id"] for t in top]; rest=[i for i in loved if i not in ids]
    ex[n]=sub("createPlaylist",name=n,songId=(ids+rest)[:100])["playlist"]["id"]
    sub("updatePlaylist",playlistId=ex[n],comment=json.dumps(w,ensure_ascii=False))
# in Featured beside it, whatever the day
prof=sub("createPlaylist",name="Seidr: Profile")["playlist"]["id"]
sub("updatePlaylist",playlistId=prof,public="true",comment=json.dumps({"v":1,"at":1,"set":{"season."+ex["Roadtrip"]:{"v":"01-01/12-31","t":1}}}))
json.dump(ex,open(OUT,"w"))
