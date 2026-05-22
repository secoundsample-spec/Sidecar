package com.vertical.vcapi.Calls;

/**
 * Contains the complete SIP configuration necessary
 * to initialize with the Softphone.
 */
public class SipUserConfig {
    public String      userName;           // User part of the URI
    public String      registrar;          // SIP registrar & proxy (ip[:port] or domain name)
    public String      authUser;           // Authorization user account
    public String      password;           // Authorization password (should be hashed?)
    public String      displayName;        // Pretty display for user

    public SipUserConfig(String _userName,
                         String _registrar,
                         String _authUser,
                         String _password,
                         String _displayName) {
        userName = _userName;
        registrar = _registrar;
        authUser = _authUser;
        password = _password;
        displayName = _displayName;
    }

}
