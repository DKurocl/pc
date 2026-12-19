//! The agent's own certificate (EC P-256, self-signed, pinned by the phone) and the TLS 1.3 server config.

use crate::proto::hex;
use aws_lc_rs::digest::{SHA256, digest};
use rustls::ServerConfig;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use std::path::Path;
use std::sync::Arc;

pub struct Identity {
    pub cert_der: Vec<u8>,
    pub key_pkcs8: Vec<u8>,
}

impl Identity {
    pub fn generate() -> Result<Identity, String> {
        let key = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256)
            .map_err(|e| e.to_string())?;
        let mut params = rcgen::CertificateParams::new(vec!["pc-agent".to_string()])
            .map_err(|e| e.to_string())?;
        params
            .distinguished_name
            .push(rcgen::DnType::CommonName, "PC Agent");
        let cert = params.self_signed(&key).map_err(|e| e.to_string())?;
        Ok(Identity {
            cert_der: cert.der().to_vec(),
            key_pkcs8: key.serialize_der(),
        })
    }

    /// SHA-256 of the whole certificate, hex: what the QR code carries and the phone pins.
    pub fn fingerprint(&self) -> String {
        hex(digest(&SHA256, &self.cert_der).as_ref())
    }

    pub fn server_config(&self) -> Result<Arc<ServerConfig>, String> {
        let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
        let config = ServerConfig::builder_with_provider(provider)
            .with_protocol_versions(&[&rustls::version::TLS13])
            .map_err(|e| e.to_string())?
            .with_no_client_auth()
            .with_single_cert(
                vec![CertificateDer::from(self.cert_der.clone())],
                PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(self.key_pkcs8.clone())),
            )
            .map_err(|e| e.to_string())?;
        Ok(Arc::new(config))
    }

    /// Loads the identity from `dir`, or makes and stores a new one. The key is stored sealed by `seal`.
    pub fn load_or_create(
        dir: &Path,
        seal: impl Fn(&[u8]) -> Result<Vec<u8>, String>,
        unseal: impl Fn(&[u8]) -> Result<Vec<u8>, String>,
    ) -> Result<Identity, String> {
        let (cert, key) = (dir.join("cert.der"), dir.join("key.sealed"));
        if let (Ok(c), Ok(k)) = (std::fs::read(&cert), std::fs::read(&key)) {
            match unseal(&k) {
                Ok(pkcs8) => {
                    let id = Identity {
                        cert_der: c,
                        key_pkcs8: pkcs8,
                    };
                    if id.server_config().is_ok() {
                        return Ok(id);
                    }
                    crate::log(
                        "stored certificate is not usable; making a new one (phones must pair again)",
                    );
                }
                Err(e) => crate::log(&format!(
                    "stored key cannot be opened ({e}); making a new one"
                )),
            }
        }
        let id = Identity::generate()?;
        std::fs::write(&key, seal(&id.key_pkcs8)?).map_err(|e| e.to_string())?;
        std::fs::write(&cert, &id.cert_der).map_err(|e| e.to_string())?;
        Ok(id)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn makes_keeps_and_reloads() {
        let dir = std::env::temp_dir().join(format!("pc-agent-tls-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let seal = |b: &[u8]| Ok(b.iter().map(|x| x ^ 0x5a).collect());
        let a = Identity::load_or_create(&dir, seal, seal).unwrap();
        assert_eq!(a.fingerprint().len(), 64);
        assert!(a.server_config().is_ok());
        let stored = std::fs::read(dir.join("key.sealed")).unwrap();
        assert_ne!(stored, a.key_pkcs8);
        let b = Identity::load_or_create(&dir, seal, seal).unwrap();
        assert_eq!(a.fingerprint(), b.fingerprint());
        // A key that cannot be opened gives a new identity rather than no server.
        let c = Identity::load_or_create(&dir, seal, |_| Err("sealed elsewhere".into())).unwrap();
        assert_ne!(a.fingerprint(), c.fingerprint());
        std::fs::remove_dir_all(dir).unwrap();
    }
}
