#!/usr/bin/env python3
"""Operator-only probe: ephemeral identity, no real contact mailboxes or messages."""
import base64,hashlib,http.client,json,pathlib,secrets,socket,ssl,struct,subprocess,tempfile,time,sys
c=json.loads(pathlib.Path('/etc/torx-relay/config.json').read_text())
onion=pathlib.Path('/var/lib/tor/torx-relay/hostname').read_text().strip()
cert=pathlib.Path(c['tlsCert']).read_text()
pin=hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()
assert c['openRegistration'] is True
assert c['serverId']=='b7be4e3f439e24a242f946ac2e2993ca800ac8b917779bc6d9c33f0d96c165b9'
assert pin=='0b25576004b9535c98b4d8c02a10e1497b393028f2be91345c75e97ee5ae100f'
ctx=ssl.create_default_context(cafile=c['tlsCert'])
def readn(s,n):
 b=b''
 while len(b)<n:
  v=s.recv(n-len(b))
  if not v: raise RuntimeError('Unexpected EOF')
  b+=v
 return b
with tempfile.TemporaryDirectory(prefix='torx-ephemeral-probe-') as d:
 key=pathlib.Path(d)/'key.pem';data=pathlib.Path(d)/'request.bin'
 subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(key)],check=True,capture_output=True)
 pub=subprocess.check_output(['openssl','pkey','-in',str(key),'-pubout','-outform','DER'])[-32:]
 def headers(path='/v1/health',domain=None):
  stamp=str(int(time.time())); nonce=secrets.token_hex(16)
  canonical='\n'.join(['TORX-RELAY-V1',domain or c['serverId'],'GET',path,stamp,nonce,hashlib.sha256(b'').hexdigest()]).encode()
  data.write_bytes(canonical)
  sig=subprocess.check_output(['openssl','pkeyutl','-sign','-inkey',str(key),'-rawin','-in',str(data)])
  return {'X-TorX-Key':base64.b64encode(pub).decode(),'X-TorX-Time':stamp,'X-TorX-Nonce':nonce,'X-TorX-Signature':base64.b64encode(sig).decode()}
 def request(h,path='/v1/health',via_onion=False):
  if via_onion:
   s=socket.create_connection(('127.0.0.1',9050),30);s.settimeout(45)
   s.sendall(b'\x05\x01\x00');assert readn(s,2)==b'\x05\x00'
   host=onion.encode();s.sendall(b'\x05\x01\x00\x03'+bytes([len(host)])+host+struct.pack('!H',443))
   answer=readn(s,4);assert answer[:2]==b'\x05\x00',answer
   length={1:4,4:16}.get(answer[3]); length=readn(s,1)[0] if answer[3]==3 else length
   assert length is not None;readn(s,length+2)
  else: s=socket.create_connection(('127.0.0.1',8443),10)
  with ctx.wrap_socket(s,server_hostname=onion) as tls:
   assert hashlib.sha256(tls.getpeercert(binary_form=True)).hexdigest()==pin
   raw='GET '+path+' HTTP/1.1\r\nHost: '+onion+'\r\nConnection: close\r\n'+''.join(k+': '+v+'\r\n' for k,v in h.items())+'\r\n'
   tls.sendall(raw.encode());response=http.client.HTTPResponse(tls);response.begin();body=response.read(4096)
   return response.status,body
 signed=headers();status,_=request(signed);assert status==200,status
 status,_=request(signed);assert status==401,status
 status,_=request(headers(domain='0'*64));assert status==401,status
 forged=headers();forged['X-TorX-Signature']=base64.b64encode(bytes(64)).decode()
 status,_=request(forged);assert status==401,status
 status,body=request(headers('/v1/messages'),'/v1/messages');assert status==200 and json.loads(body)=={'messages':[]},(status,body)
 result={'openMembership':True,'newIdentityHealth':200,'replay':401,'wrongServerId':401,'forgedSignature':401,'newMailboxEmpty':True,'serverIdentityAndPinPreserved':True}
 if '--onion' in sys.argv:
  status,_=request(headers(),via_onion=True);assert status==200,status;result['authenticatedOnionHealth']=200
 print(json.dumps(result))
