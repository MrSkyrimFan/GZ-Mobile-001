import hashlib, json, re, struct, zipfile
from pathlib import Path
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, ec

# Verify only the retained v2-signed build artifacts, following:
# https://source.android.com/docs/security/features/apksigning/v2
def u16(b, p): return struct.unpack_from("<H", b, p)[0]
def u32(b, p): return struct.unpack_from("<I", b, p)[0]
def u64(b, p): return struct.unpack_from("<Q", b, p)[0]

def fields(b):
    out, p = [], 0
    while p < len(b):
        assert p + 4 <= len(b)
        n = u32(b, p); p += 4
        assert p + n <= len(b)
        out.append(b[p:p+n]); p += n
    assert p == len(b)
    return out

def package_name(apk):
    with zipfile.ZipFile(apk) as z:
        b = z.read("AndroidManifest.xml")
    assert u16(b,0) == 3 and u32(b,4) == len(b)
    strings = None
    p = u16(b,2)
    while p < len(b):
        kind, header, size = u16(b,p), u16(b,p+2), u32(b,p+4)
        assert header >= 8 and size >= header and p + size <= len(b)
        if kind == 1:
            count, flags, start = u32(b,p+8), u32(b,p+16), u32(b,p+20)
            strings=[]
            for i in range(count):
                q=p+start+u32(b,p+header+4*i)
                if flags & 0x100:
                    n=b[q];q+=1
                    if n&0x80: q+=1
                    n=b[q];q+=1
                    if n&0x80: n=((n&0x7f)<<8)|b[q];q+=1
                    strings.append(b[q:q+n].decode("utf-8"))
                else:
                    n=u16(b,q);q+=2
                    if n&0x8000: n=((n&0x7fff)<<16)|u16(b,q);q+=2
                    strings.append(b[q:q+2*n].decode("utf-16-le"))
        elif kind == 0x102:
            assert strings is not None
            ext=p+header
            if strings[u32(b,ext+4)] == "manifest":
                start, stride, count = u16(b,ext+8),u16(b,ext+10),u16(b,ext+12)
                assert stride >= 20
                for i in range(count):
                    a=ext+start+i*stride
                    if strings[u32(b,a+4)] == "package":
                        raw=u32(b,a+8)
                        if raw != 0xffffffff: return strings[raw]
                        assert b[a+15] == 3
                        return strings[u32(b,a+16)]
        p+=size
    raise AssertionError("No package attribute")

def verify_apk(apk, receipt):
    b=Path(apk).read_bytes()
    ends=[p for p in range(max(0,len(b)-65557),len(b)-21) if b[p:p+4]==b"PK\x05\x06" and p+22+u16(b,p+20)==len(b)]
    assert len(ends)==1
    eocd=ends[0]
    assert u16(b,eocd+4)==u16(b,eocd+6)==0
    cd=u32(b,eocd+16); cd_size=u32(b,eocd+12)
    assert cd+cd_size==eocd and b[cd-16:cd]==b"APK Sig Block 42"
    size=u64(b,cd-24); start=cd-size-8
    assert start>=0 and u64(b,start)==size
    pos=start+8; v2=None
    while pos<cd-24:
        n=u64(b,pos);pos+=8
        assert n>=4 and pos+n<=cd-24
        ident=u32(b,pos)
        if ident==0x7109871a and v2 is None:v2=b[pos+4:pos+n]
        pos+=n
    assert pos==cd-24 and v2 is not None
    top=fields(v2);assert len(top)==1
    signers=fields(top[0]);assert signers
    fixed=bytearray(b[eocd:]);struct.pack_into("<I",fixed,16,start)
    sections=(memoryview(b)[:start],memoryview(b)[cd:eocd],memoryview(fixed))
    out=[]
    receipt=Path(receipt).read_text()
    for i,signer in enumerate(signers,1):
        parts=fields(signer);assert len(parts)==3
        signed,sigs,keybytes=parts
        signatures=[(u32(v,0),fields(v[4:])) for v in fields(sigs)]
        assert all(len(v)==1 for _,v in signatures)
        signed_parts=fields(signed)
        # AOSP V2SchemeSigner also writes one empty trailing length-prefixed field.
        # The signature below still verifies the complete original signed-data bytes.
        assert len(signed_parts)==3 or (len(signed_parts)==4 and signed_parts[3]==b"")
        digests=[(u32(v,0),fields(v[4:])) for v in fields(signed_parts[0])]
        assert [a for a,_ in signatures]==[a for a,_ in digests]
        assert len(set(a for a,_ in signatures))==len(signatures)
        assert all(len(v)==1 for _,v in digests)
        known={0x0101:("sha256","pss"),0x0102:("sha512","pss"),0x0103:("sha256","rsa"),0x0104:("sha512","rsa"),0x0201:("sha256","ec"),0x0202:("sha512","ec"),0x0301:("sha256","dsa")}
        supported=[a for a,_ in signatures if a in known];assert supported
        alg=max(supported,key=lambda a: (known[a][0]=="sha512",a))
        hashname,scheme=known[alg]
        h=hashes.SHA512() if hashname=="sha512" else hashes.SHA256()
        public=serialization.load_der_public_key(keybytes)
        sig=dict(signatures)[alg][0]
        if scheme=="rsa": public.verify(sig,signed,padding.PKCS1v15(),h)
        elif scheme=="pss": public.verify(sig,signed,padding.PSS(mgf=padding.MGF1(h),salt_length=h.digest_size),h)
        elif scheme=="ec": public.verify(sig,signed,ec.ECDSA(h))
        else: public.verify(sig,signed,h)
        chunks=[]
        for section in sections:
            for off in range(0,len(section),1024*1024):
                chunk=section[off:off+1024*1024]
                digest=hashlib.new(hashname)
                digest.update(b"\xa5"+struct.pack("<I",len(chunk)));digest.update(chunk)
                chunks.append(digest.digest())
        content_digest=hashlib.new(hashname,b"\x5a"+struct.pack("<I",len(chunks))+b"".join(chunks)).digest()
        assert dict(digests)[alg][0]==content_digest
        certificates=fields(signed_parts[1]);assert certificates
        certificate=x509.load_der_x509_certificate(certificates[0])
        assert certificate.public_key().public_bytes(serialization.Encoding.DER,serialization.PublicFormat.SubjectPublicKeyInfo)==keybytes
        certsha=hashlib.sha256(certificates[0]).hexdigest()
        keysha=hashlib.sha256(keybytes).hexdigest()
        for label,value in (("certificate",certsha),("public key",keysha)):
            m=re.search(r"Signer #"+str(i)+" "+label+r" SHA-256 digest:\s*([0-9a-fA-F:]+)",receipt)
            assert m and m.group(1).replace(":","").lower()==value
        out.append({"algorithm":hex(alg),"signature_verified":True,"content_digest_verified":True,"certificate_sha256":certsha,"public_key_sha256":keysha})
    assert "Verified using v2 scheme (APK Signature Scheme v2): true" in receipt
    return {"file":Path(apk).name,"size":len(b),"sha256":hashlib.sha256(b).hexdigest(),"package":package_name(apk),"v2_signers":out}
