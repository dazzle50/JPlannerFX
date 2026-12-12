/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.WorkPeriod;
import rjc.jplanner.plan.resources.Resource;
import rjc.table.Utils;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************************* Reading plan data from XML files ********************************/
/*************************************************************************************************/

public final class XmlPlanReader
{
  private final HashMap<Integer, Calendar> m_calendarsById      = new HashMap<>(); // loaded calendars keyed by saved ID
  private final HashSet<Calendar>          m_recoveredCalendars = new HashSet<>(); // loaded calendars with a discarded entry
  private Plan                             m_plan;                                 // plan currently being populated
  private XMLStreamReader                  m_xml;                                  // underlying StAX cursor for this read
  private String                           m_calendarName;                         // name of default calendar, resolved once loading finishes
  private boolean                          m_discardedSchedulingInputs;            // whether a saved scheduling input could not be restored

  /******************************************** read *********************************************/
  public Plan read( XMLStreamReader xml ) throws Exception
  {
    // read plan inputs and any retained schedule into a new plan

    // reader must be positioned on the plan-data start element
    if ( !xml.isStartElement() || !xml.getLocalName().equals( XmlLabels.XML_PLAN_DATA ) )
      throw new IOException( "XML reader is not positioned on '" + XmlLabels.XML_PLAN_DATA + "'" );

    m_plan = new Plan();
    m_xml = xml;
    m_calendarsById.clear();
    m_recoveredCalendars.clear();
    m_calendarName = null;
    m_discardedSchedulingInputs = false;

    // populate a new plan so a failed load leaves the plan owned by PlanContext unchanged
    m_plan.getDayTypes().clear();
    m_plan.getCalendars().clear();
    m_plan.getResources().clear();
    m_plan.getTasks().clear();

    // plan-level attributes (title, default start, format strings etc.) sit on this start element
    processPlanAttributes();

    boolean scheduleRead = false;
    // process known sections; invalid day references or task structure must abort the load
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      // reached the closing tag for plan-data - loading is complete
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_PLAN_DATA ) )
      {
        if ( m_plan.getTasks().isEmpty() )
          throw new IOException( "Missing tasks-data containing project task 0" );
        if ( !scheduleRead )
          finishLoad();

        // apply recovery-related freshness after restoring the saved schedule
        if ( m_discardedSchedulingInputs )
          m_plan.markScheduleOutOfDate();
        return m_plan;
      }

      // ignore text, comments, whitespace etc. between sections
      if ( !m_xml.isStartElement() )
        continue;

      String section = m_xml.getLocalName();
      if ( scheduleRead )
        throw new IOException( "Schedule results must be the last plan section" );
      if ( section.equals( XmlLabels.XML_SCHEDULE_RESULTS ) )
      {
        finishLoad();
        try
        {
          XmlScheduleResults.read( m_plan, m_xml );
        }
        catch ( Exception exception )
        {
          throw new IOException( "Invalid schedule results: " + exception.getMessage(), exception );
        }
        scheduleRead = true;
        continue;
      }

      try
      {
        // dispatch to the handler for this section, based on its element name
        switch ( section )
        {
          case XmlLabels.XML_DAY_DATA -> processDays();
          case XmlLabels.XML_CAL_DATA -> processCalendars();
          case XmlLabels.XML_RES_DATA -> processResources();
          case XmlLabels.XML_TASK_DATA -> m_discardedSchedulingInputs |= new XmlTaskReader( m_plan, m_xml ).read();

          default -> {
            // unrecognised section name - trace and skip its whole subtree
            Utils.trace( "Unhandled element '" + section + "'" );
            XmlTraversal.skipElement( m_xml );
          }
        }
      }
      catch ( Exception exception )
      {
        // skipped task definitions could silently reparent descendants; preserve the current plan instead
        if ( section.equals( XmlLabels.XML_DAY_DATA ) || section.equals( XmlLabels.XML_TASK_DATA ) )
          throw new IOException( "Invalid " + section + ": " + exception.getMessage(), exception );

        // recoverable entries and attributes are handled where the cursor position is known
        throw exception;
      }
    }

    // stream ended without ever finding the closing plan-data tag - file is truncated/corrupt
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_PLAN_DATA + "'" );
  }

  /*********************************** processPlanAttributes *************************************/
  private void processPlanAttributes()
  {
    // process plan attributes updating the plan, except calendar which is handled later
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      try
      {
        switch ( attrib )
        {
          case XmlLabels.XML_TITLE -> m_plan.setTitle( value );
          case XmlLabels.XML_START -> m_plan.setDefaultStart( DateTime.parse( value ) );
          case XmlLabels.XML_ROUNDING -> m_plan.setDefaultEndRounding( TimeSpan.parse( value ) );
          // calendar isn't loaded yet at this point, so just remember its name for later lookup
          case XmlLabels.XML_CALENDAR -> m_calendarName = value;
          case XmlLabels.XML_DT_FORMAT -> m_plan.setDateTimeFormat( value );
          case XmlLabels.XML_D_FORMAT -> m_plan.setDateFormat( value );
          case XmlLabels.XML_NOTES -> m_plan.setNotes( value );

          default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
        }
      }
      catch ( Exception exception )
      {
        // a rejected optional attribute must not discard the remaining plan properties
        Utils.trace( "Error processing plan-data attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
  }

  /***************************************** processDays *****************************************/
  private void processDays() throws Exception
  {
    // process day definitions until the end of the day-data section
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_DAY_DATA ) )
        return;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( element.equals( XmlLabels.XML_DAY ) )
      {
        try
        {
          processDay();
        }
        catch ( Exception exception )
        {
          // the collection size is the positional day index because failed definitions are never added.
          throw new IOException( "Day " + m_plan.getDayTypes().size() + ": " + exception.getMessage(), exception );
        }
      }
      else
      {
        // only day elements are expected directly inside day-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_DAY_DATA + "'" );
        XmlTraversal.skipElement( m_xml );
      }
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_DAY_DATA + "'" );
  }

  /****************************************** processDay *****************************************/
  private void processDay() throws Exception
  {
    // collect attributes for the current day definition
    String name = null;
    String work = null;

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        // id is positional (list index) not stored on DayType itself - only its format is checked here
        case XmlLabels.XML_ID -> Integer.parseInt( value );
        case XmlLabels.XML_NAME -> name = value;
        case XmlLabels.XML_WORK -> work = value;
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // collect nested work periods contained by the current day definition
    var periods = new ArrayList<WorkPeriod>();

    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_DAY ) )
        break;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( element.equals( XmlLabels.XML_PERIOD ) )
      {
        try
        {
          periods.add( processPeriod() );
        }
        catch ( Exception exception )
        {
          // preserve the nested cause while adding the period's position inside this day definition.
          throw new IOException( "Period " + periods.size() + ": " + exception.getMessage(), exception );
        }
      }
      else
      {
        // only period elements are expected directly inside a day
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_DAY + "'" );
        XmlTraversal.skipElement( m_xml );
      }
    }

    int hundredths = parseHundredths( work, 999, "Day weight" );

    // construct a complete validated definition before changing the collection.
    var day = new DayType( name, hundredths, periods );
    m_plan.getDayTypes().add( day );
  }

  /**************************************** processPeriod ****************************************/
  private WorkPeriod processPeriod() throws Exception
  {
    // read the current work-period attributes
    Time start = null;
    Time end = null;

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        // id is positional only - parsed solely to confirm it is a well-formed integer
        case XmlLabels.XML_ID -> Integer.parseInt( value );
        case XmlLabels.XML_START -> start = Time.parse( value );
        case XmlLabels.XML_END -> end = Time.parse( value );
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // ignore any unexpected child content before returning the period
    XmlTraversal.skipElement( m_xml );
    return new WorkPeriod( start, end );
  }

  /************************************** processCalendars ***************************************/
  private void processCalendars() throws Exception
  {
    // process calendar definitions until the end of the calendar-data section
    int expectedId = 0;
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_CAL_DATA ) )
        return;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_CALENDAR ) )
      {
        // only calendar elements are expected directly inside calendar-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_CAL_DATA + "'" );
        XmlTraversal.skipElement( m_xml );
        continue;
      }

      try
      {
        processCalendar( expectedId++ );
      }
      catch ( IOException | RuntimeException exception )
      {
        // one bad calendar shouldn't stop the rest of the file loading
        Utils.trace( "Error processing calendar " + ( expectedId - 1 ) + ": " + exception.getMessage() );

        // attributes can fail at the opening tag, while normal-day validation occurs at the closing tag
        if ( m_xml.isStartElement() )
          XmlTraversal.skipElement( m_xml );
      }
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_CAL_DATA + "'" );
  }

  /**************************************** processCalendar **************************************/
  private void processCalendar( int expectedId ) throws IOException, XMLStreamException
  {
    // collect attributes for the current calendar definition
    Integer id = null;
    String name = null;
    Date anchor = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        case XmlLabels.XML_ID -> id = Integer.parseInt( value );
        case XmlLabels.XML_NAME -> name = value;
        case XmlLabels.XML_ANCHOR -> anchor = Date.parse( value );
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // calendar ids must appear in file order - catches reordered or duplicated calendar blocks
    if ( id == null || id != expectedId )
      throw new IOException( "Calendar id must be " + expectedId + " but was " + id );

    var normals = new ArrayList<DayType>();
    var exceptions = new HashMap<Date, DayType>();
    boolean recovered = false;

    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_CALENDAR ) )
        break;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      try
      {
        if ( element.equals( XmlLabels.XML_NORMAL ) )
          // resolves a day-id reference into the actual DayType instance already loaded earlier
          normals.add( m_plan.getDayType( readDayReference() ) );
        else if ( element.equals( XmlLabels.XML_EXCEPTION ) )
        {
          Date date = null;
          Integer day = null;
          for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
          {
            String attrib = m_xml.getAttributeLocalName( i );
            String value = m_xml.getAttributeValue( i );
            if ( attrib.equals( XmlLabels.XML_DATE ) )
              date = Date.parse( value );
            else if ( attrib.equals( XmlLabels.XML_DAY ) )
              day = Integer.parseInt( value );
            else
              Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
          }
          if ( date == null || day == null )
            throw new IOException( "Calendar exception requires date and day" );
          DayType dayType = m_plan.getDayType( day );
          DayType previous = exceptions.put( date, dayType );
          // retain the last entry when conflicting exceptions describe the same date
          recovered |= previous != null && previous != dayType;
        }
        else
        {
          // only normal and exception elements are expected directly inside a calendar
          Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_CALENDAR + "'" );
        }
      }
      catch ( IOException | RuntimeException exception )
      {
        // one bad normal-day or exception entry shouldn't discard the whole calendar
        recovered = true;
        Utils.trace( "Error processing calendar element '" + element + "': " + exception.getMessage() );
      }

      // attribute parsing leaves the cursor at the entry's opening tag even when it fails
      XmlTraversal.skipElement( m_xml );
    }

    // a calendar needs an anchor and at least one normal day to define its cycle
    if ( anchor == null )
      throw new IOException( "Calendar requires an anchor date" );
    if ( normals.isEmpty() )
      throw new IOException( "Calendar requires at least one normal day" );

    var calendar = new Calendar( name, anchor, normals.toArray( new DayType[0] ) );
    calendar.getExceptions().putAll( exceptions );
    m_plan.getCalendars().add( calendar );
    if ( recovered )
      m_recoveredCalendars.add( calendar );

    // keep the first accepted calendar for each file ID if a later section repeats it
    m_calendarsById.putIfAbsent( id, calendar );
  }

  /************************************** readDayReference ***************************************/
  private int readDayReference() throws IOException
  {
    // collect the day attribute from the current normal-day element
    Integer day = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      if ( attrib.equals( XmlLabels.XML_DAY ) )
        day = Integer.parseInt( m_xml.getAttributeValue( i ) );
      else if ( !attrib.equals( XmlLabels.XML_ID ) )
        // id itself is expected but carries no useful value here, so it's silently ignored
        Utils.trace( "Unhandled attribute '" + attrib + "' = '" + m_xml.getAttributeValue( i ) + "'" );
    }
    if ( day == null )
      throw new IOException( "Normal calendar day reference is missing" );
    return day;
  }

  /************************************** processResources ***************************************/
  private void processResources() throws Exception
  {
    // pre-size with blank resources so processResource can populate by id in any order
    int count;
    try
    {
      count = XmlTraversal.readCount( m_xml );
    }
    catch ( IOException | NumberFormatException exception )
    {
      // an invalid count leaves the cursor at the section's opening tag
      Utils.trace( "Error processing element '" + XmlLabels.XML_RES_DATA + "': " + exception.getMessage() );
      XmlTraversal.skipElement( m_xml );
      return;
    }

    var resources = m_plan.getResources();
    resources.clear();
    for ( int i = 0; i < count; i++ )
      resources.add( new Resource() );

    // process individual resource elements until the end of the resource-data section
    while ( m_xml.hasNext() )
    {
      m_xml.next();
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_RES_DATA ) )
      {
        // ids may have been applied out of order, so rebuild any cached id/name lookups now
        resources.invalidateLookup();
        return;
      }
      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_RESOURCE ) )
      {
        // only resource elements are expected directly inside resource-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_RES_DATA + "'" );
      }
      else
      {
        try
        {
          processResource( count );
        }
        catch ( IOException | RuntimeException exception )
        {
          // one bad resource leaves its slot blank rather than aborting the whole section
          Utils.trace( "Error processing resource: " + exception.getMessage() );
        }
      }

      // attribute parsing leaves the cursor at the resource's opening tag
      XmlTraversal.skipElement( m_xml );
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_RES_DATA + "'" );
  }

  /*************************************** processResource ***************************************/
  private void processResource( int count ) throws IOException
  {
    // reads a single resource element's attributes into the resource already pre-allocated at its id
    Integer id = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
      if ( m_xml.getAttributeLocalName( i ).equals( XmlLabels.XML_ID ) )
        id = Integer.parseInt( m_xml.getAttributeValue( i ) );

    // id must resolve to one of the slots pre-allocated by processResources
    if ( id == null || id < 0 || id >= count )
      throw new IOException( "Invalid resource id: " + id );

    Resource resource = m_plan.getResource( id );
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );
      boolean schedulingInput = switch ( attrib )
      {
        case XmlLabels.XML_START, XmlLabels.XML_END, XmlLabels.XML_AVAIL, XmlLabels.XML_CALENDAR -> true;
        default -> false;
      };
      try
      {
        // each branch returns null on success, or a description of why the value was rejected
        String problem = switch ( attrib )
        {
          case XmlLabels.XML_ID -> null;
          case XmlLabels.XML_INITIALS -> resource.setValue( Resource.FIELD.Initials.ordinal(), value, true );
          case XmlLabels.XML_NAME -> resource.setValue( Resource.FIELD.Name.ordinal(), value, true );
          case XmlLabels.XML_ORG -> resource.setValue( Resource.FIELD.Organisation.ordinal(), value, true );
          case XmlLabels.XML_GROUP -> resource.setValue( Resource.FIELD.Group.ordinal(), value, true );
          case XmlLabels.XML_ROLE -> resource.setValue( Resource.FIELD.Role.ordinal(), value, true );
          case XmlLabels.XML_ALIAS -> resource.setValue( Resource.FIELD.Alias.ordinal(), value, true );
          case XmlLabels.XML_START -> resource.setValue( Resource.FIELD.Start.ordinal(), Date.parse( value ), true );
          case XmlLabels.XML_END -> resource.setValue( Resource.FIELD.End.ordinal(), Date.parse( value ), true );
          case XmlLabels.XML_AVAIL -> {
            int hundredths = parseHundredths( value, 9_999_999, "Resource availability" );
            yield resource.setValue( Resource.FIELD.Available.ordinal(), hundredths / 100.0, true );
          }
          case XmlLabels.XML_CALENDAR -> {
            int calendarId = Integer.parseInt( value );
            Calendar calendar = m_calendarsById.get( calendarId );
            if ( calendar == null )
              throw new IOException( "Invalid resource calendar id: " + calendarId );
            m_discardedSchedulingInputs |= m_recoveredCalendars.contains( calendar );
            yield resource.setValue( Resource.FIELD.Calendar.ordinal(), calendar, true );
          }
          case XmlLabels.XML_COMMENT -> resource.setValue( Resource.FIELD.Comment.ordinal(), value, true );
          case XmlLabels.XML_COST -> "TODO loading resource attribute '" + attrib + "'";
          default -> "Unhandled attribute '" + attrib + "' = '" + value + "'";
        };
        if ( problem != null )
        {
          m_discardedSchedulingInputs |= schedulingInput;
          Utils.trace( "Resource " + id + ": " + problem );
        }
      }
      catch ( Exception exception )
      {
        // keep the resource and mark retained results stale if a scheduling input was discarded
        m_discardedSchedulingInputs |= schedulingInput;
        Utils.trace( "Resource " + id + " attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
  }

  /*************************************** parseHundredths ***************************************/
  private int parseHundredths( String value, int maximum, String label )
  {
    // parse plain decimal digits as exact hundredths and reject finer precision
    String text = value == null ? "" : value.trim();
    if ( !text.matches( "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)" ) )
      throw new IllegalArgumentException( label + " must be a plain decimal number" );

    int point = text.indexOf( '.' );
    int fractionStart = point < 0 ? text.length() : point + 1;
    int fractionLength = text.length() - fractionStart;
    if ( fractionLength > 2 )
      throw new IllegalArgumentException( label + " must have at most two decimal places" );

    int start = text.charAt( 0 ) == '+' || text.charAt( 0 ) == '-' ? 1 : 0;
    int wholeEnd = point < 0 ? text.length() : point;
    int whole = start == wholeEnd ? 0 : Integer.parseInt( text, start, wholeEnd, 10 );
    if ( whole > maximum / 100 )
      throw new IllegalArgumentException( label + " must be between 0 and " + maximum / 100.0 );

    int hundredths = whole * 100;
    if ( fractionLength > 0 )
      hundredths += 10 * ( text.charAt( fractionStart ) - '0' );
    if ( fractionLength == 2 )
      hundredths += text.charAt( fractionStart + 1 ) - '0';

    if ( hundredths > maximum || text.charAt( 0 ) == '-' && hundredths != 0 )
      throw new IllegalArgumentException( label + " must be between 0 and " + maximum / 100.0 );
    return hundredths;
  }

  /***************************************** finishLoad ******************************************/
  private void finishLoad()
  {
    // resolve a saved default by name and remember a failed lookup for the freshness check
    if ( m_calendarName != null && !m_calendarName.isBlank() )
    {
      for ( var calendar : m_plan.getCalendars() )
        if ( m_calendarName.equals( calendar.getName() ) )
        {
          m_plan.setDefaultCalendar( calendar );
          m_discardedSchedulingInputs |= m_recoveredCalendars.contains( calendar );
          return;
        }

      m_discardedSchedulingInputs = true;
    }

    if ( !m_plan.getCalendars().isEmpty() )
    {
      // use the first calendar when the saved default is unavailable or unspecified
      Utils.trace( "Default calendar '" + m_calendarName + "' not found; using calendar 0" );
      m_plan.setDefaultCalendar( m_plan.getCalendar( 0 ) );
      m_discardedSchedulingInputs |= m_recoveredCalendars.contains( m_plan.getDefaultCalendar() );
    }
    else
    {
      // calendar-data section was absent or empty - plan has no calendars at all
      m_discardedSchedulingInputs = true;
      Utils.trace( "No calendars loaded" );
    }
  }

}
