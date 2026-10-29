package com.amarsoft.osf.server;

/** Servlet entry contract; Object arguments keep this fixture independent of servlet versions. */
public class MicroServiceServlet {
    public void doGet(Object request, Object response) { doPost(request, response); }
    public void doPost(Object request, Object response) { fixture.osf.Business.work(); }
}
