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

import org.apache.commons.lang3.StringUtils;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import fr.paris.lutece.util.httpaccess.HttpAccess;
import fr.paris.lutece.util.httpaccess.HttpAccessService;
import fr.paris.lutece.util.httpaccess.HttpClientConfiguration;
import fr.paris.lutece.util.httpaccess.PropertiesHttpClientConfiguration;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * HTTP client dedicated to the ANTS API.
 * <p>
 * It owns one {@link HttpAccessService}, with its own connection pool, built once at startup on a fresh copy of the global
 * <code>httpAccess.*</code> configuration in which only the ANTS timeouts and the pool size change: the shared configuration of
 * {@link HttpAccessService#getInstance( )} is never modified. A timeout left empty keeps the global timeout; an invalid timeout is logged
 * as an error and the global timeout is used.
 * </p>
 */
@ApplicationScoped
public class AntsHttpClient
{
    private static final Logger LOGGER = LogManager.getLogger( );
    /** Read timeout of the ANTS calls, in milliseconds (empty: global httpAccess.socketTimeout) */
    public static final String PROPERTY_SOCKET_TIMEOUT = "workflow-appointmentants.ants.api.socketTimeout";

    /** Connection timeout of the ANTS calls, in milliseconds (empty: global httpAccess.connectionTimeout) */
    public static final String PROPERTY_CONNECTION_TIMEOUT = "workflow-appointmentants.ants.api.connectionTimeout";

    /** Size of the connection pool dedicated to the ANTS API */
    public static final String PROPERTY_MAX_CONNECTIONS = "workflow-appointmentants.ants.api.maxConnections";

    /** Default size of the connection pool dedicated to the ANTS API (a single host) */
    public static final int DEFAULT_MAX_CONNECTIONS = 20;

    private static final String LOG_PREFIX = "workflow-appointmentants - ANTS HTTP client";

    private HttpAccessService _httpAccessService;
    private HttpAccess _httpAccess;

    /**
     * Builds the dedicated HTTP client from the plugin configuration
     */
    @PostConstruct
    void init( )
    {
        Config config = ConfigProvider.getConfig( );
        init( config.getOptionalValue( PROPERTY_SOCKET_TIMEOUT, String.class ).orElse( null ),
                config.getOptionalValue( PROPERTY_CONNECTION_TIMEOUT, String.class ).orElse( null ),
                config.getOptionalValue( PROPERTY_MAX_CONNECTIONS, String.class ).orElse( null ) );
    }

    /**
     * Builds the dedicated HTTP client from the given values
     *
     * @param strSocketTimeout
     *            the read timeout in milliseconds, empty for the global timeout
     * @param strConnectionTimeout
     *            the connection timeout in milliseconds, empty for the global timeout
     * @param strMaxConnections
     *            the size of the connection pool, empty for the default size
     */
    void init( String strSocketTimeout, String strConnectionTimeout, String strMaxConnections )
    {
        // a fresh copy of the global configuration: the configuration of the shared singleton is never modified
        HttpClientConfiguration configuration = new PropertiesHttpClientConfiguration( );
        configuration.setSocketTimeout( parsePositive( PROPERTY_SOCKET_TIMEOUT, strSocketTimeout, configuration.getSocketTimeout( ) ) );
        configuration.setConnectionTimeout( parsePositive( PROPERTY_CONNECTION_TIMEOUT, strConnectionTimeout, configuration.getConnectionTimeout( ) ) );

        int nMaxConnections = parsePositive( PROPERTY_MAX_CONNECTIONS, strMaxConnections, DEFAULT_MAX_CONNECTIONS );
        configuration.setConnectionPoolEnabled( true );
        configuration.setConnectionPoolMaxTotalConnection( nMaxConnections );
        configuration.setConnectionPoolMaxConnectionPerHost( nMaxConnections );

        _httpAccessService = new HttpAccessService( configuration );
        _httpAccess = new HttpAccess( _httpAccessService, _httpAccessService );

        LOGGER.info( "{} - socket timeout: {} ms, connection timeout: {} ms, pool: {} connections", LOG_PREFIX,
                configuration.getSocketTimeout( ), configuration.getConnectionTimeout( ), nMaxConnections );
    }

    /**
     * Closes the connection pool of the dedicated HTTP client
     */
    @PreDestroy
    void close( )
    {
        if ( _httpAccessService != null )
        {
            try
            {
                _httpAccessService.getHttpClient( ).close( );
            }
            catch( IOException e )
            {
                LOGGER.error( "{} - the HTTP client could not be closed", LOG_PREFIX, e );
            }
        }
    }

    /**
     * Gives the HttpAccess bound to the dedicated HTTP client
     *
     * @return the HttpAccess used for every ANTS call
     */
    public HttpAccess getHttpAccess( )
    {
        return _httpAccess;
    }

    /**
     * Gives the configuration of the dedicated HTTP client
     *
     * @return the configuration, a copy distinct from the global one
     */
    public HttpClientConfiguration getHttpClientConfiguration( )
    {
        return _httpAccessService.getHttpClientConfiguration( );
    }

    /**
     * Reads a strictly positive integer; an empty value gives the fallback, an invalid one is logged as an error and gives the fallback
     *
     * @param strKey
     *            the property key, for the log
     * @param strValue
     *            the value read
     * @param fallback
     *            the value used when the value is empty or invalid
     * @return the value read, or the fallback
     */
    static Integer parsePositive( String strKey, String strValue, Integer fallback )
    {
        if ( StringUtils.isBlank( strValue ) )
        {
            return fallback;
        }
        try
        {
            int nValue = Integer.parseInt( strValue.trim( ) );
            if ( nValue > 0 )
            {
                return nValue;
            }
        }
        catch( NumberFormatException e )
        {
            // logged below
        }
        LOGGER.error( "{} - invalid value '{}' for {}: a strictly positive number of milliseconds or connections is expected, {} is used",
                LOG_PREFIX, strValue, strKey, fallback == null ? "the global setting" : fallback );
        return fallback;
    }
}
