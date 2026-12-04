package com.github.redebug.agent.http.jakarta;

import com.github.redebug.agent.RequestCapture.BodyBuffer;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public final class CapturingRequestWrapper extends HttpServletRequestWrapper {
    private final BodyBuffer body;
    private ServletInputStream inputStream;

    public CapturingRequestWrapper(HttpServletRequest request, BodyBuffer body) {
        super(request);
        this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        if (inputStream == null) inputStream = new CapturingInputStream(super.getInputStream(), body);
        return inputStream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    private static final class CapturingInputStream extends ServletInputStream {
        private final ServletInputStream delegate;
        private final BodyBuffer body;

        private CapturingInputStream(ServletInputStream delegate, BodyBuffer body) {
            this.delegate = delegate;
            this.body = body;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) body.append(value);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = delegate.read(bytes, offset, length);
            if (count > 0) body.append(bytes, offset, count);
            return count;
        }

        @Override public boolean isFinished() { return delegate.isFinished(); }
        @Override public boolean isReady() { return delegate.isReady(); }
        @Override public void setReadListener(ReadListener listener) { delegate.setReadListener(listener); }
    }
}
