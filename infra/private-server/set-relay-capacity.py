#!/usr/bin/env python3
"""Root-only, bounded sender-capacity update; preserve server identity and mailbox."""
import argparse,datetime,json,os,pathlib,shutil,ssl,hashlib,subprocess,tempfile
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("--sender-messages",type=int,required=True)
args=parser.parse_args()
if os.geteuid()!=0:raise SystemExit("Run as root")
p=pathlib.Path("/etc/torx-relay/config.json")
original=p.read_bytes();c=json.loads(original);st=p.stat()
old=int(c.get("senderMessages",256));global_limit=int(c.get("globalMessages",4096))
if not 1<=args.sender_messages<=global_limit<=4096:raise SystemExit("Capacity must stay within configured global cap")
cert=pathlib.Path(c["tlsCert"]).read_text()
pin=hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()
backup=pathlib.Path("/root")/("torx-capacity-backup-"+datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ"))
backup.mkdir(mode=0o700)
shutil.copy2(p,backup/"config.json")
def replace(data):
 fd,tmp=tempfile.mkstemp(prefix=".torx-config-",dir=str(p.parent))
 try:
  with os.fdopen(fd,"wb") as f:
   os.fchmod(f.fileno(),st.st_mode&0o777);os.fchown(f.fileno(),st.st_uid,st.st_gid)
   f.write(data);f.flush();os.fsync(f.fileno())
  os.replace(tmp,p)
 finally:
  pathlib.Path(tmp).unlink(missing_ok=True)
updated=dict(c);updated["senderMessages"]=args.sender_messages
try:
 replace((json.dumps(updated,indent=2)+"\n").encode())
 subprocess.run(["systemctl","restart","torx-relay"],check=True)
 subprocess.run(["systemctl","is-active","--quiet","torx-relay"],check=True)
 after=json.loads(p.read_bytes())
 if {k:v for k,v in after.items() if k!="senderMessages"}!={k:v for k,v in c.items() if k!="senderMessages"}:raise RuntimeError("Unexpected configuration change")
 if hashlib.sha256(ssl.PEM_cert_to_DER_cert(pathlib.Path(after["tlsCert"]).read_text())).hexdigest()!=pin:raise RuntimeError("Certificate changed")
 print(json.dumps(dict(previousSenderMessages=old,senderMessages=args.sender_messages,globalMessages=global_limit,backup=str(backup),service="active",identityAndCertificatePreserved=True,mailboxUntouched=True)),flush=True)
except BaseException:
 replace(original)
 subprocess.run(["systemctl","restart","torx-relay"],check=False)
 raise
