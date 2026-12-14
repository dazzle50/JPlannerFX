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

package rjc.jplanner.plan.calendars;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import rjc.jplanner.plan.days.DayType;
import rjc.table.Utils;
import rjc.table.data.types.Date;

/*************************************************************************************************/
/********************************* Single calendar for planning **********************************/
/*************************************************************************************************/

public class Calendar implements WorkingCalendar
{
  private String                 m_name;        // name of calendar
  private Date                   m_cycleAnchor; // anchor date of calendar cycle
  private ArrayList<DayType>     m_normal;      // normal basic cycle days
  private HashMap<Date, DayType> m_exceptions;  // exceptions override normal days

  public enum FIELD
  {
    Name, Anchor, Exceptions, Cycle, Normal
  }

  /**************************************** constructor ******************************************/
  public Calendar( DayType day )
  {
    // construct simple new calendar
    m_name = "New";
    m_cycleAnchor = Date.of( 2000, 1, 1 );
    m_normal = new ArrayList<>();
    m_normal.add( day );
    m_exceptions = new HashMap<>();
  }

  /**************************************** constructor ******************************************/
  public Calendar( String name, Date date, DayType... normal )
  {
    // construct a repeating calendar with no dated overrides
    this( name, date, Arrays.asList( normal ), Map.of() );
  }

  /**************************************** constructor ******************************************/
  public Calendar( String name, Date date, List<DayType> normals, Map<Date, DayType> exceptions )
  {
    // copy the supplied cycle and overrides before the calendar is installed in a plan
    m_name = name;
    m_cycleAnchor = date;
    m_normal = new ArrayList<>( normals );
    m_exceptions = new HashMap<>( exceptions );
  }

  /**************************************** validatedName ****************************************/
  public static String validatedName( String name )
  {
    // apply the same name rules when importing or editing a calendar
    String cleaned = name == null ? "" : Utils.clean( name );
    if ( cleaned.length() < 1 || cleaned.length() > 40 )
      throw new IllegalArgumentException( "Name length not between 1 and 40 characters" );
    return cleaned;
  }

  /**************************************** addException *****************************************/
  void addException( int day, int month, int year, DayType daytype )
  {
    // add exception to this calendar
    m_exceptions.put( Date.of( year, month, day ), daytype );
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    return m_name;
  }

  public String toStringLong()
  {
    return Utils.name( this ) + "[" + m_name + ", " + m_cycleAnchor + ", " + m_normal + "]";
  }

  /******************************************* getName *******************************************/
  public String getName()
  {
    return m_name;
  }

  /****************************************** getAnchor ******************************************/
  public Date getAnchor()
  {
    return m_cycleAnchor;
  }

  /***************************************** getNormals ******************************************/
  public List<DayType> getNormals()
  {
    // expose the cycle for reading, with edits routed through the owning calendar list
    return Collections.unmodifiableList( m_normal );
  }

  /**************************************** getExceptions ****************************************/
  public Map<Date, DayType> getExceptions()
  {
    // expose overrides for reading, with edits routed through the owning calendar list
    return Collections.unmodifiableMap( m_exceptions );
  }

  /******************************************* getValue ******************************************/
  public Object getValue( int field )
  {
    // determine which normal field is wanted
    int normal = field >= FIELD.Normal.ordinal() ? field - FIELD.Normal.ordinal() : 0;

    // return value for the different fields
    switch ( FIELD.values()[field - normal] )
    {
      case Name:
        return m_name;
      case Anchor:
        return m_cycleAnchor;
      case Cycle:
        return m_normal.size();
      case Exceptions:
        return m_exceptions.size();
      case Normal:
        return normal < m_normal.size() ? m_normal.get( normal ) : null;
      default:
        throw new IllegalArgumentException( "Unrecognised field " + field );
    }
  }

  /******************************************** isBlank ******************************************/
  public boolean isBlank( int field )
  {
    // normal is blank if beyond cycle
    return field >= FIELD.Normal.ordinal() + m_normal.size();
  }

  /****************************************** setValue *******************************************/
  String setValue( int field, Object newValue, boolean commit )
  {
    // set/check field value and return null if successful/possible
    int normal = field >= FIELD.Normal.ordinal() ? field - FIELD.Normal.ordinal() : 0;

    switch ( FIELD.values()[field - normal] )
    {
      case Name:
        // validate the name before changing it
        try
        {
          String newName = validatedName( newValue == null ? null : newValue.toString() );
          if ( commit )
            m_name = newName;
          return null;
        }
        catch ( IllegalArgumentException failure )
        {
          return failure.getMessage();
        }

      case Anchor:
        // any valid date can be used as cycle anchor
        if ( newValue instanceof Date date )
        {
          if ( commit )
            m_cycleAnchor = date;
          return null;
        }
        return "Not date: " + Utils.objectsString( newValue );

      case Exceptions:
        if ( !( newValue instanceof Map<?, ?> exceptions ) )
          return "Exceptions must be a map of dates to day types";

        // validate all entries before changing the calendar to avoid partial updates
        var replacement = new HashMap<Date, DayType>();
        for ( var entry : exceptions.entrySet() )
        {
          if ( !( entry.getKey() instanceof Date date ) || !( entry.getValue() instanceof DayType day ) )
            return "Each exception requires a date and a day type";
          replacement.put( date, day );
        }
        if ( commit )
        {
          // copy first so caller maps and undo snapshots never become live calendar state
          m_exceptions.clear();
          m_exceptions.putAll( replacement );
        }
        return null;

      case Cycle:
        // check new value is integer and in range
        if ( newValue instanceof Integer length )
        {
          if ( length < 1 || length > 99 )
            return "Value not between 1 and 99";
          if ( commit )
            return "Cannot commit integer";
          return null;
        }

        // copy and validate the replacement before exposing any change to the cycle
        if ( !( newValue instanceof List<?> normals ) )
          return "Cycle must be a list of day types";
        if ( normals.isEmpty() || normals.size() > 99 )
          return "Array size not between 1 and 99";

        var replacementNormals = new ArrayList<DayType>( normals.size() );
        for ( var value : normals )
        {
          if ( !( value instanceof DayType day ) )
            return "Each cycle position requires a day type";
          replacementNormals.add( day );
        }
        if ( commit )
          m_normal = replacementNormals;
        return null;

      default:
        // setting normal day-types
        if ( normal >= m_normal.size() )
          return "Normal beyond cycle length";
        if ( newValue instanceof DayType day )
        {
          if ( commit )
            m_normal.set( normal, day );
          return null;
        }
        return "Not day-type: " + Utils.objectsString( newValue );

    }
  }

  /***************************************** isWorking *******************************************/
  public boolean isWorking( Date date )
  {
    // return whether date is working or not
    return getDayType( date ).hasWorkingTime();
  }

  /***************************************** getDayType ******************************************/
  @Override
  public DayType getDayType( Date date )
  {
    // if exception exists return it, otherwise return normal cycle day
    DayType day = m_exceptions.get( date );
    if ( day != null )
      return day;

    return getNormalDayType( date );
  }

  /************************************** getNormalDayType ***************************************/
  public DayType getNormalDayType( Date date )
  {
    // widen before subtracting so distant dates retain their cycle across the compact date range
    int normal = (int) Math.floorMod( (long) date.getEpochDay() - m_cycleAnchor.getEpochDay(), m_normal.size() );

    return m_normal.get( normal );
  }
}
