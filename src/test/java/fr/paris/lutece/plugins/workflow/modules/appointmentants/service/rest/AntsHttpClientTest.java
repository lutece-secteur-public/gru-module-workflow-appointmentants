/*
 * Copyright (c) 2002-2026, City of Paris
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 *
 *  1. Redistributions of source code must retain the above copyright notice
 *     and the following disclaimer.
 *
 *  2. Redistributions in binary form must reproduce the above copyright notice
 *     and the following disclaimer in the documentation and/or other materials
 *     provided with the distribution.
 *
 *  3. Neither the name of 'Mairie de Paris' nor 'Lutece' nor the names of its
 *     contributors may be used to endorse or promote products derived from
 *     this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDERS OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 *
 * License 1.0
 */
package fr.paris.lutece.plugins.workflow.modules.appointmentants.service.rest;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import fr.paris.lutece.plugins.workflow.modules.appointmentants.service.TaskAntsAppointmentService;
import fr.paris.lutece.test.LuteceTestCase;
import fr.paris.lutece.util.httpaccess.HttpAccessException;
import fr.paris.lutece.util.httpaccess.HttpAccessService;
import fr.paris.lutece.util.httpaccess.HttpClientConfiguration;
import fr.paris.lutece.util.httpaccess.PropertiesHttpClientConfiguration;
import jakarta.enterprise.inject.spi.CDI;

/**
 * Covers the HTTP client dedicated to the ANTS API: its own timeouts against a slow local server, the fallback on the global timeouts, a
 * saturated pool, and the global HTTP configuration left untouched.
 */
public class AntsHttpClientTest extends LuteceTestCase
{
    private static final long MAX_DURATION_MS = 3000;
    private static final String BODY = "{\"status\":\"ok\"}";

    private HttpServer _server;
    private ExecutorService _serverExecutor;
    private CountDownLatch _release;
    private List<AntsHttpClient> _clients;
    private String _strSlowUrl;
    private String _strFastUrl;

    /**
     * Starts a local server: /slow answers after 10 s (or when the test ends), /fast answers at once
     *
     * @throws IOException
     *             if the server cannot start
     */
    @BeforeEach
    public void startServer( ) throws IOException
    {
        CountDownLatch release = new CountDownLatch( 1 );
        _release = release;
        _clients = new ArrayList<>( );
        _server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress( ), 0 ), 0 );
        _serverExecutor = Executors.newCachedThreadPool( );
        _server.setExecutor( _serverExecutor );
        _server.createContext( "/slow", exchange -> {
            try
            {
                release.await( 10, TimeUnit.SECONDS );
            }
            catch( InterruptedException e )
            {
                Thread.currentThread( ).interrupt( );
            }
            answer( exchange );
        } );
        _server.createContext( "/fast", AntsHttpClientTest::answer );
        _server.start( );
        String strBase = "http://" + _server.getAddress( ).getHostString( ) + ":" + _server.getAddress( ).getPort( );
        _strSlowUrl = strBase + "/slow";
        _strFastUrl = strBase + "/fast";
    }

    /**
     * Stops the local server and closes the clients
     */
    @AfterEach
    public void stopServer( )
    {
        _release.countDown( );
        _clients.forEach( AntsHttpClient::close );
        _server.stop( 0 );
        _serverExecutor.shutdownNow( );
    }

    private static void answer( HttpExchange exchange ) throws IOException
    {
        byte [ ] content = BODY.getBytes( StandardCharsets.UTF_8 );
        try
        {
            exchange.sendResponseHeaders( 200, content.length );
            try ( OutputStream out = exchange.getResponseBody( ) )
            {
                out.write( content );
            }
        }
        catch( IOException e )
        {
            // the client gave up: nothing to answer
        }
        finally
        {
            exchange.close( );
        }
    }

    private AntsHttpClient newClient( String strSocketTimeout, String strConnectionTimeout, String strMaxConnections )
    {
        AntsHttpClient client = new AntsHttpClient( );
        client.init( strSocketTimeout, strConnectionTimeout, strMaxConnections );
        _clients.add( client );
        return client;
    }

    /**
     * With an ANTS socket timeout, a slow ANTS API makes the call fail in less than 3 s, and the global HTTP configuration is unchanged
     */
    @Test
    public void testSlowServerFailsWithinTheAntsTimeout( )
    {
        HttpClientConfiguration globalConfiguration = HttpAccessService.getInstance( ).getHttpClientConfiguration( );
        Integer nGlobalSocketTimeout = globalConfiguration.getSocketTimeout( );
        Integer nGlobalConnectionTimeout = globalConfiguration.getConnectionTimeout( );

        AntsHttpClient client = newClient( "500", "500", null );

        long lStart = System.currentTimeMillis( );
        Assertions.assertThrows( HttpAccessException.class, ( ) -> client.getHttpAccess( ).doGet( _strSlowUrl ) );
        long lDuration = System.currentTimeMillis( ) - lStart;
        Assertions.assertTrue( lDuration < MAX_DURATION_MS, "the call lasted " + lDuration + " ms" );

        // the ANTS client has its own configuration
        Assertions.assertNotSame( globalConfiguration, client.getHttpClientConfiguration( ) );
        Assertions.assertEquals( Integer.valueOf( 500 ), client.getHttpClientConfiguration( ).getSocketTimeout( ) );
        Assertions.assertEquals( Integer.valueOf( 500 ), client.getHttpClientConfiguration( ).getConnectionTimeout( ) );

        // the global configuration, and any configuration read afterwards, keep the global timeouts
        Assertions.assertSame( globalConfiguration, HttpAccessService.getInstance( ).getHttpClientConfiguration( ) );
        Assertions.assertEquals( nGlobalSocketTimeout, globalConfiguration.getSocketTimeout( ) );
        Assertions.assertEquals( nGlobalConnectionTimeout, globalConfiguration.getConnectionTimeout( ) );
        PropertiesHttpClientConfiguration readAfterwards = new PropertiesHttpClientConfiguration( );
        Assertions.assertEquals( nGlobalSocketTimeout, readAfterwards.getSocketTimeout( ) );
        Assertions.assertEquals( nGlobalConnectionTimeout, readAfterwards.getConnectionTimeout( ) );
    }

    /**
     * The ANTS client, the REST calls and the service are CDI beans wired together
     */
    @Test
    public void testBeansAreInjected( )
    {
        AntsHttpClient client = CDI.current( ).select( AntsHttpClient.class ).get( );
        Assertions.assertNotNull( client.getHttpAccess( ) );
        Assertions.assertNotNull( CDI.current( ).select( TaskAntsAppointmentRest.class ).get( ) );
        Assertions.assertNotNull( CDI.current( ).select( TaskAntsAppointmentService.class ).get( ) );
    }

    /**
     * The dedicated client still answers a responsive ANTS API
     *
     * @throws HttpAccessException
     *             if the call fails
     */
    @Test
    public void testFastServerAnswers( ) throws HttpAccessException
    {
        // a generous timeout: this test proves the client works, not its timing
        AntsHttpClient client = newClient( "10000", "10000", null );
        Assertions.assertEquals( BODY, client.getHttpAccess( ).doGet( _strFastUrl ) );
    }

    /**
     * Empty values keep the global timeouts and the default pool size
     */
    @Test
    public void testEmptyValuesKeepTheGlobalTimeouts( )
    {
        PropertiesHttpClientConfiguration global = new PropertiesHttpClientConfiguration( );
        AntsHttpClient client = newClient( "", null, " " );
        Assertions.assertEquals( global.getSocketTimeout( ), client.getHttpClientConfiguration( ).getSocketTimeout( ) );
        Assertions.assertEquals( global.getConnectionTimeout( ), client.getHttpClientConfiguration( ).getConnectionTimeout( ) );
        Assertions.assertEquals( Integer.valueOf( AntsHttpClient.DEFAULT_MAX_CONNECTIONS ),
                client.getHttpClientConfiguration( ).getConnectionPoolMaxTotalConnection( ) );
        Assertions.assertEquals( Integer.valueOf( AntsHttpClient.DEFAULT_MAX_CONNECTIONS ),
                client.getHttpClientConfiguration( ).getConnectionPoolMaxConnectionPerHost( ) );
    }

    /**
     * Invalid values fall back on the global timeouts and the default pool size, without exception
     */
    @Test
    public void testInvalidValuesFallBackOnTheGlobalTimeouts( )
    {
        PropertiesHttpClientConfiguration global = new PropertiesHttpClientConfiguration( );
        AntsHttpClient client = newClient( "5s", "-1", "0" );
        Assertions.assertEquals( global.getSocketTimeout( ), client.getHttpClientConfiguration( ).getSocketTimeout( ) );
        Assertions.assertEquals( global.getConnectionTimeout( ), client.getHttpClientConfiguration( ).getConnectionTimeout( ) );
        Assertions.assertEquals( Integer.valueOf( AntsHttpClient.DEFAULT_MAX_CONNECTIONS ),
                client.getHttpClientConfiguration( ).getConnectionPoolMaxTotalConnection( ) );

        Assertions.assertEquals( Integer.valueOf( 1500 ), AntsHttpClient.parsePositive( "key", " 1500 ", 10 ) );
        Assertions.assertEquals( Integer.valueOf( 10 ), AntsHttpClient.parsePositive( "key", "abc", 10 ) );
        Assertions.assertNull( AntsHttpClient.parsePositive( "key", "abc", null ) );
    }

    /**
     * A saturated pool of one connection: the waiting calls get the connection as soon as the call holding it times out, so three concurrent
     * calls to a slow ANTS API all fail, in less than 3 s altogether
     *
     * @throws Exception
     *             if the calls cannot be run
     */
    @Test
    public void testSaturatedPoolFailsWithinTheAntsTimeouts( ) throws Exception
    {
        AntsHttpClient client = newClient( "500", "500", "1" );
        Assertions.assertEquals( Integer.valueOf( 1 ), client.getHttpClientConfiguration( ).getConnectionPoolMaxConnectionPerHost( ) );

        ExecutorService callers = Executors.newFixedThreadPool( 3 );
        try
        {
            long lStart = System.currentTimeMillis( );
            List<Future<Boolean>> results = new ArrayList<>( );
            for ( int i = 0; i < 3; i++ )
            {
                results.add( callers.submit( ( ) -> {
                    try
                    {
                        client.getHttpAccess( ).doGet( _strSlowUrl );
                        return false;
                    }
                    catch( HttpAccessException e )
                    {
                        return true;
                    }
                } ) );
            }
            for ( Future<Boolean> result : results )
            {
                Assertions.assertTrue( result.get( MAX_DURATION_MS, TimeUnit.MILLISECONDS ), "a call to the slow server succeeded" );
            }
            long lDuration = System.currentTimeMillis( ) - lStart;
            Assertions.assertTrue( lDuration < MAX_DURATION_MS, "the calls lasted " + lDuration + " ms" );
            // each call waited for the previous one: the pool of one connection was really shared
            Assertions.assertTrue( lDuration >= 1000, "the calls lasted only " + lDuration + " ms: the pool was not saturated" );
        }
        finally
        {
            callers.shutdownNow( );
        }
    }
}
