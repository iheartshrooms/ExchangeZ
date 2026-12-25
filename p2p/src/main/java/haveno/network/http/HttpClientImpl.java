/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.network.http;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import com.google.inject.Inject;
import com.runjva.sourceforge.jsocks.protocol.Socks5Proxy;

import haveno.common.ThreadUtils;
import haveno.common.app.Version;
import haveno.common.util.Utilities;
import haveno.network.Socks5ProxyProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import monero.common.NetworkUtils;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.socket.ConnectionSocketFactory;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.pool.PoolReusePolicy;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

@Slf4j
public class HttpClientImpl implements HttpClient {
    @Nullable
    private Socks5ProxyProvider socks5ProxyProvider;
    @Nullable
    private volatile HttpURLConnection connection;
    @Nullable
    private volatile CloseableHttpClient closeableHttpClient;
    private static final long SHUTDOWN_TIMEOUT_MS = 5000l;

    @Getter
    @Setter
    private volatile String baseUrl;
    @Setter
    private boolean ignoreSocks5Proxy;
    @Getter
    private final String uid;
    private boolean hasPendingRequest;
    private long requestGen;
    private final Object requestLock = new Object(); // guards request ownership and its cancellable resources
    protected volatile int connectTimeoutMs = (int) TimeUnit.SECONDS.toMillis(120);
    protected volatile int readTimeoutMs = (int) TimeUnit.SECONDS.toMillis(120);

    @Inject
    public HttpClientImpl(@Nullable Socks5ProxyProvider socks5ProxyProvider) {
        this.socks5ProxyProvider = socks5ProxyProvider;
        uid = UUID.randomUUID().toString();
    }

    public HttpClientImpl(String baseUrl) {
        this.baseUrl = baseUrl;
        uid = UUID.randomUUID().toString();
    }

    @Override
    public void shutDown() {
        HttpURLConnection connectionToClose;
        CloseableHttpClient closeableHttpClientToClose;
        synchronized (requestLock) {
            if (!hasPendingRequest) return;
            requestGen++;
            hasPendingRequest = false;
            connectionToClose = connection;
            closeableHttpClientToClose = closeableHttpClient;
            connection = null;
            closeableHttpClient = null;
        }
        try {
            ThreadUtils.awaitTask(() -> doShutDown(connectionToClose, closeableHttpClientToClose), SHUTDOWN_TIMEOUT_MS);
        } catch (Exception e) {
            // ignore
        }
    }

    private void doShutDown(HttpURLConnection connection, CloseableHttpClient closeableHttpClient) {
        try {
            if (connection != null) connection.disconnect();
        } catch (Exception ignore) {
        }
        try {
            if (closeableHttpClient != null) {
                closeableHttpClient.close();
            }
        } catch (Exception ignore) {
        }
    }

    @Override
    public boolean hasPendingRequest() {
        synchronized (requestLock) {
            return hasPendingRequest;
        }
    }

    @Override
    public String get(String param,
                      @Nullable String headerKey,
                      @Nullable String headerValue) throws IOException {
        return doRequest(param, HttpMethod.GET, headerKey, headerValue);
    }

    @Override
    public String post(String param,
                       @Nullable String headerKey,
                       @Nullable String headerValue) throws IOException {
        return doRequest(param, HttpMethod.POST, headerKey, headerValue);
    }

    private String doRequest(String param,
                             HttpMethod httpMethod,
                             @Nullable String headerKey,
                             @Nullable String headerValue) throws IOException {
        String requestBaseUrl = checkNotNull(baseUrl, "baseUrl must be set before calling doRequest");
        long gen;
        synchronized (requestLock) {
            checkArgument(!hasPendingRequest,
                    "We got called on the same HttpClient again while a request is still open.");
            hasPendingRequest = true;
            gen = ++requestGen;
        }

        try {
            Socks5Proxy socks5Proxy = getSocks5Proxy(socks5ProxyProvider);
            if (ignoreSocks5Proxy || socks5Proxy == null || NetworkUtils.isLoopbackUrl(requestBaseUrl)) {
                return requestWithoutProxy(requestBaseUrl, param, httpMethod, headerKey, headerValue, gen);
            } else {
                return doRequestWithProxy(requestBaseUrl, param, httpMethod, socks5Proxy, headerKey, headerValue, gen);
            }
        } finally {
            synchronized (requestLock) {
                if (requestGen == gen) {
                    connection = null;
                    closeableHttpClient = null;
                    hasPendingRequest = false;
                }
            }
        }
    }

    public void cancelPendingRequest() {
        shutDown();
    }

    private String requestWithoutProxy(String baseUrl,
                                       String param,
                                       HttpMethod httpMethod,
                                       @Nullable String headerKey,
                                       @Nullable String headerValue,
                                       long gen) throws IOException {
        long ts = System.currentTimeMillis();
        String loggedParam = toLoggedParam(param, httpMethod);
        log.debug("requestWithoutProxy: URL={}, loggedParam={}, httpMethod={}", baseUrl, loggedParam, httpMethod);
        HttpURLConnection connection = null;
        try {
            String spec = httpMethod == HttpMethod.GET ? baseUrl + param : baseUrl;
            URL url = new URL(spec);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod(httpMethod.name());
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestProperty("User-Agent", "haveno/" + Version.VERSION);
            if (headerKey != null && headerValue != null) {
                connection.setRequestProperty(headerKey, headerValue);
            }

            if (httpMethod == HttpMethod.POST) connection.setDoOutput(true);
            synchronized (requestLock) {
                if (requestGen != gen) throw new IOException("Request was canceled");
                this.connection = connection;
            }

            if (httpMethod == HttpMethod.POST) {
                try (OutputStream outputStream = connection.getOutputStream()) {
                    outputStream.write(param.getBytes(StandardCharsets.UTF_8));
                }
            }

            int responseCode = connection.getResponseCode();
            if (responseCode == 200) {
                String response;
                try (InputStream inputStream = connection.getInputStream()) {
                    response = convertInputStreamToString(inputStream);
                }
                log.debug("Response from {} with loggedParam {} took {} ms. Data size:{}, response: {}",
                        baseUrl,
                        loggedParam,
                        System.currentTimeMillis() - ts,
                        Utilities.readableFileSize(response.getBytes().length),
                        Utilities.toTruncatedString(response));
                return response;
            } else {
                try (InputStream errorStream = connection.getErrorStream()) {
                    if (errorStream != null) {
                        String error = convertInputStreamToString(errorStream);
                        log.info("Received errorMsg '{}' with responseCode {} from {}. Response took: {} ms. loggedParam: {}",
                                error,
                                responseCode,
                                baseUrl,
                                System.currentTimeMillis() - ts,
                                loggedParam);
                        throw new HttpException(error, responseCode);
                    } else {
                        log.info("Response with responseCode {} from {}. Response took: {} ms. loggedParam: {}",
                                responseCode,
                                baseUrl,
                                System.currentTimeMillis() - ts,
                                loggedParam);
                        throw new HttpException("Request failed", responseCode);
                    }
                }
            }
        } catch (Throwable t) {
            String message = "Error at requestWithoutProxy with url " + baseUrl + " and param " + loggedParam +
                    ". Throwable=" + t.getMessage();
            throw new IOException(message, t);
        } finally {
            doShutDown(connection, null);
        }
    }

    private String doRequestWithProxy(String baseUrl,
                                      String param,
                                      HttpMethod httpMethod,
                                      Socks5Proxy socks5Proxy,
                                      @Nullable String headerKey,
                                      @Nullable String headerValue,
                                      long gen) throws IOException {
        long ts = System.currentTimeMillis();
        String loggedParam = toLoggedParam(param, httpMethod);
        log.debug("doRequestWithProxy: baseUrl={}, loggedParam={}, httpMethod={}", baseUrl, loggedParam, httpMethod);
        // This code is adapted from:
        //  http://stackoverflow.com/a/25203021/5616248

        InetSocketAddress socksAddress = new InetSocketAddress(socks5Proxy.getInetAddress(), socks5Proxy.getPort());
        CloseableHttpClient httpclient = null;
        try {
            httpclient = createProxiedHttpClient(socks5Proxy);
            synchronized (requestLock) {
                if (requestGen != gen) throw new IOException("Request was canceled");
                this.closeableHttpClient = httpclient;
            }

            HttpClientContext context = HttpClientContext.create();
            context.setAttribute("socks.address", socksAddress);

            HttpUriRequest request = getHttpUriRequest(httpMethod, baseUrl, param);
            request.setHeader("User-Agent", "haveno/" + Version.VERSION);
            if (headerKey != null && headerValue != null) {
                request.setHeader(headerKey, headerValue);
            }

            try (CloseableHttpResponse httpResponse = httpclient.execute(request, context)) {
                int statusCode = httpResponse.getCode();
                String response = "";
                if (httpResponse.getEntity() != null) {
                    response = convertInputStreamToString(httpResponse.getEntity().getContent());
                }
                if (statusCode == 200) {
                    log.debug("Response from {} took {} ms. Data size:{}, response: {}, loggedParam: {}",
                            baseUrl,
                            System.currentTimeMillis() - ts,
                            Utilities.readableFileSize(response.getBytes().length),
                            Utilities.toTruncatedString(response),
                            loggedParam);
                    return response;
                } else {
                    log.info("Received errorMsg '{}' with statusCode {} from {}. Response took: {} ms. loggedParam: {}",
                            response,
                            statusCode,
                            baseUrl,
                            System.currentTimeMillis() - ts,
                            loggedParam);
                    throw new HttpException(response, statusCode);
                }
            }
        } catch (Throwable t) {
            String message = "Error at doRequestWithProxy with url " + baseUrl + " and param " + loggedParam +
                    ". Throwable=" + t.getMessage();
            throw new IOException(message, t);
        } finally {
            doShutDown(null, httpclient);
        }
    }

    /**
     * ExchangeZ: downloads a whole file (e.g. an app update) to {@code target}, through Tor unless
     * this client ignores the proxy or has none, following redirects.
     *
     * @param progress told the bytes received so far and the file's size (-1 if unknown)
     */
    public void download(String url, File target, BiConsumer<Long, Long> progress) throws IOException {
        Socks5Proxy socks5Proxy = ignoreSocks5Proxy ? null : getSocks5Proxy(socks5ProxyProvider);
        if (socks5Proxy == null) {
            HttpURLConnection direct = (HttpURLConnection) new URL(url).openConnection();
            direct.setConnectTimeout(connectTimeoutMs);
            direct.setReadTimeout(readTimeoutMs);
            direct.setRequestProperty("User-Agent", "haveno/" + Version.VERSION);
            try {
                if (direct.getResponseCode() != 200) throw new IOException("Download of " + url + " failed with HTTP " + direct.getResponseCode());
                copy(direct.getInputStream(), target, direct.getContentLengthLong(), progress);
            } finally {
                direct.disconnect();
            }
            return;
        }
        try (CloseableHttpClient httpclient = createProxiedHttpClient(socks5Proxy)) {
            HttpClientContext context = HttpClientContext.create();
            context.setAttribute("socks.address", new InetSocketAddress(socks5Proxy.getInetAddress(), socks5Proxy.getPort()));
            HttpGet request = new HttpGet(url);
            request.setHeader("User-Agent", "haveno/" + Version.VERSION);
            try (CloseableHttpResponse response = httpclient.execute(request, context)) {
                if (response.getCode() != 200 || response.getEntity() == null) throw new IOException("Download of " + url + " failed with HTTP " + response.getCode());
                copy(response.getEntity().getContent(), target, response.getEntity().getContentLength(), progress);
            }
        }
    }

    // ExchangeZ: no download is allowed to fill the disk; installers are a few hundred MB
    private static final long MAX_DOWNLOAD_BYTES = 1024L * 1024 * 1024;

    private static void copy(InputStream in, File target, long size, BiConsumer<Long, Long> progress) throws IOException {
        if (size > MAX_DOWNLOAD_BYTES) throw new IOException("Download is too big (" + size + " bytes)");
        try (InputStream source = in; OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[1 << 16];
            long received = 0;
            int read;
            while ((read = source.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                received += read;
                if (received > MAX_DOWNLOAD_BYTES) throw new IOException("Download is too big (over " + MAX_DOWNLOAD_BYTES + " bytes)");
                progress.accept(received, size);
            }
        }
    }

    // a client that connects through the Tor (SOCKS5) proxy, leaving host names for Tor to resolve
    private CloseableHttpClient createProxiedHttpClient(Socks5Proxy socks5Proxy) {
        // HC 5.6 routes plain HTTP via DefaultHttpClientConnectionOperator + SocketConfig socks
        // proxy (not ConnectionSocketFactory.connectSocket). Keep custom socket factories for
        // HTTPS TLS upgrade; pair with FakeDnsResolver so .onion hostnames stay unresolved.
        var reg = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", SocksConnectionSocketFactory.INSTANCE)
                .register("https", new SocksSSLConnectionSocketFactory(SSLContexts.createSystemDefault()))
                .build();

        DnsResolver dnsResolver = socks5Proxy.resolveAddrLocally()
                ? SystemDefaultDnsResolver.INSTANCE
                : new FakeDnsResolver();
        PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager(
                reg,
                PoolConcurrencyPolicy.STRICT,
                PoolReusePolicy.LIFO,
                TimeValue.ofMinutes(5),
                null,
                dnsResolver,
                null);
        InetSocketAddress socksAddress = new InetSocketAddress(socks5Proxy.getInetAddress(), socks5Proxy.getPort());
        cm.setDefaultSocketConfig(SocketConfig.custom()
                .setSocksProxyAddress(socksAddress)
                .setSoTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .build());
        cm.setDefaultConnectionConfig(ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
                .setSocketTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .build());
        return checkNotNull(HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
                        .setResponseTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                        .build())
                .build());
    }

    // ExchangeZ: a POST body can hold something private (a trade alert code), so logs and errors give only its size
    private static String toLoggedParam(String param, HttpMethod httpMethod) {
        return httpMethod == HttpMethod.POST ? "(" + (param == null ? 0 : param.length()) + " characters)" : param;
    }

    private HttpUriRequest getHttpUriRequest(HttpMethod httpMethod, String baseUrl, String param)
            throws UnsupportedEncodingException {
        switch (httpMethod) {
            case GET:
                return new HttpGet(baseUrl + param);
            case POST:
                HttpPost httpPost = new HttpPost(baseUrl);
                httpPost.setEntity(new StringEntity(param, ContentType.TEXT_PLAIN.withCharset(StandardCharsets.UTF_8)));
                return httpPost;

            default:
                throw new IllegalArgumentException("HttpMethod not supported: " + httpMethod);
        }
    }

    @Nullable
    private Socks5Proxy getSocks5Proxy(Socks5ProxyProvider socks5ProxyProvider) {
        if (socks5ProxyProvider == null) {
            return null;
        }

        // We use the custom socks5ProxyHttp.
        Socks5Proxy socks5Proxy = socks5ProxyProvider.getSocks5ProxyHttp();
        if (socks5Proxy != null) {
            return socks5Proxy;
        }

        // If not set we request socks5ProxyProvider.getSocks5Proxy()
        // which delivers the btc proxy if set, otherwise the internal proxy.
        return socks5ProxyProvider.getSocks5Proxy();
    }

    private String convertInputStreamToString(InputStream inputStream) throws IOException {
        BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(inputStream));
        StringBuilder stringBuilder = new StringBuilder();
        String line;
        while ((line = bufferedReader.readLine()) != null) {
            stringBuilder.append(line);
        }
        return stringBuilder.toString();
    }

    @Override
    public String toString() {
        return "HttpClientImpl{" +
                "\n     socks5ProxyProvider=" + socks5ProxyProvider +
                ",\n     baseUrl='" + baseUrl + '\'' +
                ",\n     ignoreSocks5Proxy=" + ignoreSocks5Proxy +
                ",\n     uid='" + uid + '\'' +
                ",\n     connection=" + connection +
                ",\n     httpclient=" + closeableHttpClient +
                "\n}";
    }
}
