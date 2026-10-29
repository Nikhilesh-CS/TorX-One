#!/usr/bin/env python3
"""Probe only an ephemeral identity's mailbox; never read real contact messages.
Requires the public config obtained through trusted SSH and Python cryptography.
"""
import argparse,base64,hashlib,http.client,json,pathlib,secrets,ssl,time,urllib.parse
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding,PublicFormat
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
p=argparse.ArgumentParser(); p.add_argument('config'); p.add_argument('--report'); a=p.parse_args()
c=json.loads(pathlib.Path(a.config).read_text(encoding='utf-8-sig')); u=urllib.parse.urlsplit(c['endpoint'])
assert u.scheme=='https' and u.hostname and not u.hostname.endswith('.onion') and not u.path and not u.query and not u.fragment and not u.username and not u.password
assert len(c['serverId'])==64 and len(c['certificateSha256'])==64
# The bootstrap certificate conveys no trust: authenticate its exact DER against
# the SSH-transferred pin before using it as a CA or sending signed requests.
pem=ssl.get_server_certificate((u.hostname,u.port or 443),timeout=20)
assert hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest()==c['certificateSha256'], 'Certificate pin mismatch'
ctx=ssl.create_default_context(cadata=pem)
key=Ed25519PrivateKey.generate(); public=key.public_key().public_bytes(Encoding.Raw,PublicFormat.Raw)
mailbox=hashlib.sha256(public).hexdigest(); latencies=[]
def headers(method,path,body,domain=None):
 stamp=str(int(time.time())); nonce=secrets.token_hex(16)
 canonical='\n'.join(['TORX-RELAY-V1',domain or c['serverId'],method,path,stamp,nonce,hashlib.sha256(body).hexdigest()]).encode()
 return {'X-TorX-Key':base64.b64encode(public).decode(),'X-TorX-Time':stamp,'X-TorX-Nonce':nonce,'X-TorX-Signature':base64.b64encode(key.sign(canonical)).decode(),'Content-Type':'application/json'}
def request(method,path,value=None,auth=None,expect=200):
 body=b'' if value is None else json.dumps(value,separators=(',',':')).encode()
 conn=http.client.HTTPSConnection(u.hostname,u.port or 443,context=ctx,timeout=20); start=time.monotonic()
 try:
  conn.request(method,path,body,auth if auth is not None else headers(method,path,body)); r=conn.getresponse(); data=r.read(16385)
  assert len(data)<=16384 and r.status==expect, (method,path,r.status,expect)
  latencies.append(round(time.monotonic()-start,3)); return json.loads(data) if data else None
 finally:conn.close()
auth=headers('GET','/v1/health',b'');request('GET','/v1/health',auth=auth);request('GET','/v1/health',auth=auth,expect=401)
request('GET','/v1/health',auth=headers('GET','/v1/health',b'',domain='0'*64),expect=401)
forged=headers('GET','/v1/health',b'');forged['X-TorX-Signature']=base64.b64encode(bytes(64)).decode();request('GET','/v1/health',auth=forged,expect=401)
assert request('GET','/v1/messages')=={'messages':[]}
nonce=secrets.token_bytes(12); plain=secrets.token_bytes(32); cipher=AESGCM(AESGCM.generate_key(bit_length=256)); aad=b'TorX isolated relay probe'
payload=nonce+cipher.encrypt(nonce,plain,aad)
m={'id':hashlib.sha256(payload).hexdigest(),'recipient':mailbox,'expiresAt':int(time.time())+60,'payload':base64.b64encode(payload).decode()}
request('POST','/v1/messages',m,expect=202);request('POST','/v1/messages',m)
received=request('GET','/v1/messages'); assert received=={'messages':[m]}
wire=base64.b64decode(received['messages'][0]['payload']); assert cipher.decrypt(wire[:12],wire[12:],aad)==plain
request('POST','/v1/ack',{'ids':[m['id']]});assert request('GET','/v1/messages')=={'messages':[]}
request('POST','/v1/messages',m);assert request('GET','/v1/messages')=={'messages':[]}
result={'endpoint':c['endpoint'],'exactPinHostnameAndValidityVerified':True,'signedHealth':200,'replay':401,'wrongServerId':401,'forgedSignature':401,'isolatedEncryptedMailboxSubmitRetrieveAck':True,'duplicateBeforeAndAfterAckRejected':True,'realContactMailboxesAccessed':False,'requestSeconds':latencies}
print(json.dumps(result,indent=2))
if a.report:pathlib.Path(a.report).write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
